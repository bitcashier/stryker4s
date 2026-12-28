package stryker4s.run

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import fansi.Color.*
import mutationtesting.{MutantResult, MutantStatus}
import stryker4s.config.{Config, TimeoutScope}
import stryker4s.extension.DurationExtensions.HumanReadableExtension
import stryker4s.model.{
  InitialTestRunCoverageReport,
  InitialTestRunResult,
  MutantId,
  MutantWithId,
  NoCoverageInitialTestRun
}
import stryker4s.testkit.{LogMatchers, Stryker4sIOSuite}
import stryker4s.testrunner.api.{CoverageReport, TestFile}
import stryker4s.testutil.TestData
import stryker4s.testutil.stubs.TestRunnerStub

import scala.concurrent.duration.*

class TestRunnerTest extends Stryker4sIOSuite with LogMatchers with TestData {

  val coverageTestNames = Seq.empty[TestFile]
  implicit val config: Config = Config.default
  private val perMutant: Config =
    Config.default.copy(mutantRun = Config.default.mutantRun.copy(timeoutScope = TimeoutScope.PerMutant))

  test("timeoutRunner initialTestRun should complete the timeout after the initial testrun") {
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      sut = TestRunner.timeoutRunner(timeout, initialTestRunner())
      _ <- sut.use(_.initialTestRun())
    } yield timeout

    op.flatMap(_.tryGet).map(a => assert(a.isDefined))
  }

  test("timeoutRunner initialTestRun should use the reported timeout if available") {
    val reportedTimeout = 2.seconds
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      emptyReport = CoverageReport(Map.empty[MutantId, Seq[TestFile]])
      innerTR = initialTestRunner(
        InitialTestRunCoverageReport(true, emptyReport, emptyReport, reportedTimeout, Seq.empty)
      )
      sut = TestRunner.timeoutRunner(timeout, innerTR)
      _ <- sut.use(_.initialTestRun())
    } yield timeout

    op.flatMap(_.tryGet)
      .map(_.value.duration)
      .assertEquals((reportedTimeout * 1.5) + config.timeout)
      .assertLoggedInfo(s"Timeout set to 8 seconds (${LightGray("net 2 seconds")})")
  }

  test("timeoutRunner initialTestRun should not log the timeout setting if timeout has already been completed") {
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      _ <- timeout.complete(10.seconds)
      sut = TestRunner.timeoutRunner(timeout, initialTestRunner())
      _ <- sut.use(_.initialTestRun())
    } yield timeout

    op.assertNotLoggedInfo("Timeout set to ")
  }

  test("timeoutRunner runMutant should timeout slow mutant runs") {
    val mutant = createMutant
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      // Set timeout to something short
      _ <- timeout.complete(1.millisecond)
      // TestRunner is slower than timeout
      sut = TestRunner.timeoutRunner(timeout, timeoutRunner(100.milliseconds, mutant))
      result <- sut.use(_.runMutant(mutant, coverageTestNames))
    } yield result

    op
      .assertEquals(
        mutant.toMutantResult(MutantStatus.Timeout, statusReason = "Timeout of 1 millisecond exceeded.".some)
      )
      .assertLoggedDebug(s"Mutant ${mutant.id} timed out after 1 millisecond")
  }

  test("timeoutRunner runMutant should recreate the inner resource after a timeout") {
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      // Set timeout to something short
      _ <- timeout.complete(1.millisecond)
      log <- Ref[IO].of(List.empty[String])
      innerTR = recreateLoggingTestRunner(log, timeoutRunner(100.milliseconds, createMutant))
      sut = TestRunner.timeoutRunner(timeout, innerTR)
      _ <- sut.use(_.runMutant(createMutant, coverageTestNames))
    } yield log

    op.flatMap(_.get).assertEquals(List("open", "close", "open", "close"))
  }

  test("timeoutRunner runMutant should not timeout fast mutant runs") {
    val mutant = createMutant
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      // Set timeout to something short
      _ <- timeout.complete(100.millis)
      // TestRunner is slower than timeout
      sut = TestRunner.timeoutRunner(timeout, timeoutRunner(1.milliseconds, mutant))
      result <- sut.use(_.runMutant(mutant, coverageTestNames))
    } yield result

    op.asserting { result =>
      assertEquals(result, mutant.toMutantResult(MutantStatus.Killed))
      assertNotLoggedDebug(s"Mutant ${mutant.id} timed out after")
    }
  }

  test("timeoutRunner runMutant times a process's later mutants out after their covering test files' time") {
    implicit val config: Config = perMutant.copy(timeout = 50.millis)
    val mutant = createMutant
    val fastTests = Seq(TestFile("FastSpec", Seq.empty, Some(1.millisecond)))
    val op = for {
      timeout <- Deferred[IO, FiniteDuration]
      _ <- timeout.complete(10.seconds)
      sut = TestRunner.timeoutRunner(timeout, timeoutRunner(200.milliseconds, mutant))
      results <- sut.use(runner => runner.runMutant(mutant, fastTests).product(runner.runMutant(mutant, fastTests)))
    } yield results

    op.asserting { case (first, second) =>
      // A new process's first mutant loads classes: the global timeout
      assertEquals(first.status, MutantStatus.Killed)
      assertEquals(second.status, MutantStatus.Timeout)
    }
  }

  test("mutantTimeout is the timeout of the covering test files' time") {
    implicit val config: Config = perMutant
    val tests = Seq(TestFile("ASpec", Seq.empty, Some(2.seconds)), TestFile("BSpec", Seq.empty, Some(1.second)))

    assertEquals(TestRunner.mutantTimeout(60.seconds, tests, warm = true), (3.seconds * 1.5) + config.timeout)
  }

  test("mutantTimeout is never more than the global timeout") {
    implicit val config: Config = perMutant
    val tests = Seq(TestFile("SlowSpec", Seq.empty, Some(100.seconds)))

    assertEquals(TestRunner.mutantTimeout(60.seconds, tests, warm = true), 60.seconds)
  }

  test("mutantTimeout is the global timeout for a process's first mutant") {
    implicit val config: Config = perMutant
    val tests = Seq(TestFile("ASpec", Seq.empty, Some(1.second)))

    assertEquals(TestRunner.mutantTimeout(60.seconds, tests, warm = false), 60.seconds)
  }

  test("mutantTimeout is the global timeout when a covering test file has no time") {
    implicit val config: Config = perMutant
    val tests = Seq(TestFile("ASpec", Seq.empty, Some(1.second)), TestFile("BSpec", Seq.empty, None))

    assertEquals(TestRunner.mutantTimeout(60.seconds, tests, warm = true), 60.seconds)
  }

  test("mutantTimeout is the global timeout when no covering test file is named") {
    implicit val config: Config = perMutant
    assertEquals(TestRunner.mutantTimeout(60.seconds, Seq.empty, warm = true), 60.seconds)
  }

  test("mutantTimeout is the global timeout with the global timeout scope (the default)") {
    val tests = Seq(TestFile("ASpec", Seq.empty, Some(1.second)))

    assertEquals(TestRunner.mutantTimeout(60.seconds, tests, warm = true), 60.seconds)
  }

  test("retryRunner should retry after a first attempt fails") {
    val mutant = createMutant
    val secondResult = mutant.toMutantResult(MutantStatus.Killed)
    val op = for {
      log <- Ref[IO].of(List.empty[String])
      innerTR = recreateLoggingTestRunner(
        log,
        Resource.pure(new TestRunnerStub(Seq(() => fail("first attempt should be retried"), () => secondResult)))
      )
      sut = TestRunner.retryRunner(innerTR)
      result <- sut.use(_.runMutant(mutant, coverageTestNames))
      logResults <- log.get
    } yield (result, logResults)

    op.asserting { case (result, log) =>
      assertEquals(log, List("open", "close", "open", "close"))
      assertEquals(result, secondResult)
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 2 more time(s)"
      )
    }
  }

  test("retryRunner should report a mutant as Error after 3 failures") {
    val mutant = createMutant
    val op = for {
      log <- Ref[IO].of(List.empty[String])
      stubResults = (1 to 3).toList.map(_ => () => fail("attempt should be retried"))
      sut = TestRunner.retryRunner(
        recreateLoggingTestRunner(log, Resource.pure(new TestRunnerStub(stubResults)))
      )
      result <- sut.use(_.runMutant(mutant, coverageTestNames))
      logResults <- log.get
    } yield (result, logResults)

    op.asserting { case (result, log) =>
      assertEquals(log, List("open", "close", "open", "close", "open", "close", "open", "close"))
      assertEquals(result, mutant.toMutantResult(MutantStatus.RuntimeError))
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 2 more time(s)"
      )
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 1 more time(s)"
      )
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 0 more time(s)"
      )
    }
  }

  test("retryRunner should only report as Error after 3 failed attempts") {
    val mutant = createMutant
    val thirdResult = mutant.toMutantResult(MutantStatus.Killed)
    val op = for {
      log <- Ref[IO].of(List.empty[String])
      stubResults = Seq(
        () => fail("attempt should be retried"),
        () => fail("attempt should be retried"),
        () => thirdResult
      )
      sut = TestRunner.retryRunner(
        recreateLoggingTestRunner(log, Resource.pure(new TestRunnerStub(stubResults)))
      )
      result <- sut.use(_.runMutant(mutant, coverageTestNames))
      logResults <- log.get
    } yield (result, logResults)

    op.asserting { case (result, log) =>
      assertEquals(log, List("open", "close", "open", "close", "open", "close"))
      assertEquals(result, thirdResult)
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 2 more time(s)"
      )
      assertLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 1 more time(s)"
      )
      assertNotLoggedDebug(
        s"Testrunner crashed for mutant ${mutant.id}. Starting a new one and retrying this mutant 0 more time(s)"
      )
    }
  }

  test("maxReuseTestRunner should not recreate if reuse is not reached yet") {
    val mutants = List(createMutant, createMutant)
    val expectedResults = mutants.map(_.toMutantResult(MutantStatus.Killed))
    val reuse = 3
    val op = for {
      log <- Ref[IO].of(List.empty[String])
      innerTR = recreateLoggingTestRunner(log, Resource.pure(new TestRunnerStub(expectedResults.map(() => _))))
      sut = TestRunner.maxReuseTestRunner(reuse, innerTR)
      result <- sut.use { tr =>
        mutants.traverse(tr.runMutant(_, coverageTestNames))
      }
      logResults <- log.get
    } yield (result, logResults)

    op.asserting { case (result, log) =>
      assertEquals(log, List("open", "close"))
      assertEquals(result, expectedResults)
      assertNotLoggedInfo(s"Testrunner has run for $reuse/$reuse times. Restarting it...")
    }
  }

  test("maxReuseTestRunner should recreate when reuse is reached") {
    val mutants = List(createMutant, createMutant, createMutant)
    val expectedResults = mutants.map(_.toMutantResult(MutantStatus.Killed))
    val reuse = 2
    val op = for {
      log <- Ref[IO].of(List.empty[String])
      innerTR = recreateLoggingTestRunner(log, Resource.pure(new TestRunnerStub(expectedResults.map(() => _))))
      sut = TestRunner.maxReuseTestRunner(reuse, innerTR)
      result <- sut.use { tr =>
        mutants.traverse(tr.runMutant(_, coverageTestNames))
      }
      logResults <- log.get
    } yield (result, logResults)

    op.asserting { case (result, log) =>
      assertEquals(log, List("open", "close", "open", "close"))
      assertEquals(result, expectedResults)
      assertLoggedInfo(s"Testrunner has run for $reuse/$reuse times. Restarting it...")
    }
  }

  def initialTestRunner(result: InitialTestRunResult = NoCoverageInitialTestRun(true)): Resource[IO, TestRunner] =
    Resource.pure(new TestRunner {
      def initialTestRun(): IO[InitialTestRunResult] = IO.pure(result)
      def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult] = ???
    })

  def timeoutRunner(sleep: FiniteDuration, result: MutantWithId): Resource[IO, TestRunner] =
    Resource.pure(new TestRunner {
      def initialTestRun(): IO[InitialTestRunResult] = ???
      def runMutant(mutant: MutantWithId, testNames: Seq[TestFile]): IO[MutantResult] =
        IO.sleep(sleep).as(result.toMutantResult(MutantStatus.Killed))
    })

  def recreateLoggingTestRunner(
      log: Ref[IO, List[String]],
      testRunner: Resource[IO, TestRunner]
  ): Resource[IO, TestRunner] =
    Resource
      .make(log.update(_ :+ "open"))(_ => log.update(_ :+ "close"))
      .flatMap(_ => testRunner)

}
