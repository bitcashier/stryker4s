package stryker4s.run

import cats.data.NonEmptyList
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import fansi.Color
import mutationtesting.{MutantResult, MutantStatus}
import stryker4s.config.{Config, TimeoutScope}
import stryker4s.extension.DurationExtensions.HumanReadableExtension
import stryker4s.extension.ResourceExtensions.*
import stryker4s.log.Logger
import stryker4s.model.{InitialTestRunResult, MutantWithId}
import stryker4s.testrunner.api.TestFile

import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*

trait TestRunner {
  def initialTestRun(): IO[InitialTestRunResult]
  def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult]
}

/** Wrapping testrunners to add functionality to existing testrunners
  */
object TestRunner {

  /** Times each mutant's test run out, after the global timeout (`timeout-factor` x the initial test run's time +
    * `timeout`, completed by the initial test run) or a timeout of its own (see [[mutantTimeout]]). A timed out run's
    * process is replaced.
    */
  def timeoutRunner(timeout: Deferred[IO, FiniteDuration], inner: Resource[IO, TestRunner])(implicit
      config: Config,
      log: Logger
  ): Resource[IO, TestRunner] =
    inner.selfRecreatingResource { (testRunnerF, releaseAndSwap) =>
      // Whether the current process has run tests: a new one loads every class its first tests touch
      Ref[IO].of(false).map { processHasRun =>
        new TestRunner {
          override def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult] =
            for {
              runner <- testRunnerF
              global <- timeout.get
              warm <- processHasRun.getAndSet(true)
              time = mutantTimeout(global, testNames, warm)
              result <- runner
                .runMutant(mutant, testNames)
                .timeoutTo(
                  time,
                  IO(log.debug(s"Mutant ${mutant.id} timed out after ${time.toHumanReadable}")) *>
                    processHasRun.set(false) *>
                    releaseAndSwap
                      .as(
                        mutant.toMutantResult(
                          MutantStatus.Timeout,
                          statusReason = s"Timeout of ${time.toHumanReadable} exceeded.".some
                        )
                      )
                ) <* IO.cede
            } yield result

          override def initialTestRun(): IO[InitialTestRunResult] =
            for {
              runner <- testRunnerF
              t <- runner.initialTestRun().timed
              (timedDuration, result) = t
              _ <- processHasRun.set(true)
              // Use reported duration if its available, or timed duration as a backup
              duration = result.reportedDuration.getOrElse(timedDuration)

              setTimeout = calculateTimeout(duration)
              isSet <- timeout.complete(setTimeout)
              _ <-
                IO.whenA(isSet) {
                  IO(log.info(s"Timeout set to ${setTimeout.toHumanReadable} (${Color
                      .LightGray(s"net ${duration.toHumanReadable}")})"))
                }
            } yield result
        }
      }
    }

  /** `timeout-factor` x the net time + `timeout` */
  def calculateTimeout(netTime: FiniteDuration)(implicit config: Config): FiniteDuration =
    FiniteDuration((netTime.toMillis * config.timeoutFactor).toLong, TimeUnit.MILLISECONDS) + config.timeout

  /** A mutant's timeout. With the `per-mutant` timeout scope, the timeout of the time its covering test files took in
    * the initial test run, never more than the global one. The global one when the timeout scope is `global`, when the
    * process has not run tests yet (`warm` false: its first tests load classes), and when no covering test file has a
    * time (an older test-runner, or a test runner that runs every test).
    */
  def mutantTimeout(global: FiniteDuration, testNames: Seq[TestFile], warm: Boolean)(implicit
      config: Config
  ): FiniteDuration =
    config.mutantRun.timeoutScope match {
      case TimeoutScope.Global    => global
      case TimeoutScope.PerMutant =>
        NonEmptyList
          .fromList(testNames.toList)
          .filter(_ => warm)
          .flatMap(_.traverse(_.duration))
          .map(durations => calculateTimeout(durations.reduceLeft(_ + _)))
          .fold(global)(_ min global)
    }

  def retryRunner(
      inner: Resource[IO, TestRunner]
  )(implicit log: Logger): Resource[IO, TestRunner] =
    inner.selfRecreatingResource { (testRunnerF, releaseAndSwap) =>
      IO {
        new TestRunner {

          override def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult] =
            retryRunMutation(mutant, testNames)

          def retryRunMutation(
              mutant: MutantWithId,
              testNames: Seq[TestFile],
              retriesLeft: Long = 2
          ): IO[MutantResult] = {
            testRunnerF.flatMap(_.runMutant(mutant, testNames)).handleErrorWith { _ =>
              // On error, get a new testRunner and set it
              IO(
                log.debug(
                  s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant $retriesLeft more time(s)"
                )
              ) *>
                // Release old resource and make a new one, then retry the mutation
                releaseAndSwap *>
                (if (retriesLeft > 0) retryRunMutation(mutant, testNames, retriesLeft - 1)
                 else IO.pure(mutant.toMutantResult(MutantStatus.RuntimeError)))
            }
          }
          override def initialTestRun(): IO[InitialTestRunResult] =
            testRunnerF.flatMap(_.initialTestRun())
        }
      }
    }

  def maxReuseTestRunner(maxReuses: Int, inner: Resource[IO, TestRunner])(implicit
      log: Logger
  ): Resource[IO, TestRunner] =
    inner.selfRecreatingResource { (testRunnerF, releaseAndSwap) =>
      Ref[IO].of(0).map { usesRef =>
        new TestRunner {
          def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult] = for {
            uses <- usesRef.getAndUpdate(_ + 1)
            _ <-
              // If the limit has been reached, create a new testrunner
              IO.whenA(uses == maxReuses) {
                IO(log.info(s"Testrunner has run for $uses/$maxReuses times. Restarting it...")) *>
                  releaseAndSwap *>
                  usesRef.set(1)
              }
            runner <- testRunnerF
            result <- runner.runMutant(mutant, testNames)
          } yield result

          override def initialTestRun(): IO[InitialTestRunResult] = for {
            _ <- usesRef.update(_ + 1)
            runner <- testRunnerF
            result <- runner.initialTestRun()
          } yield result
        }
      }
    }
}
