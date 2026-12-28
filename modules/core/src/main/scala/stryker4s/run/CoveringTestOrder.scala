package stryker4s.run

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import fs2.io.file.{Files, Path}
import io.circe.Json
import mutationtesting.{Location, MutantResult, MutantStatus, MutationTestResult}
import stryker4s.log.Logger
import stryker4s.testrunner.api.TestFile

/** A mutant, by what stays the same from one run to the next (its id does not): its file, relative to the base
  * directory with `/` separators as in a report, its mutator, its replacement and its location.
  */
final case class MutantKey(file: String, mutatorName: String, replacement: String, location: Location)

/** The order a mutant's covering test files run in. A mutant's test run stops after the first test file that fails, so
  * the one likeliest to kill it goes first:
  *   1. the test files that killed the mutant in the previous report (`previous-report`), when one is given;
  *   1. then the test files that killed the most mutants so far in this run;
  *   1. then the fastest, by their time in the initial test run (a test file without one last).
  *
  * Ties keep the coverage's order. Whether a mutant is killed does not depend on the order, as long as test files do
  * not depend on each other, but which test file kills it first does: `killedBy` names the tests of that one only.
  */
final class CoveringTestOrder private (
    previousKillers: Map[MutantKey, Set[String]],
    killCounts: Ref[IO, Map[String, Int]]
) {

  def order(mutant: MutantKey, testFiles: Seq[TestFile]): IO[Seq[TestFile]] =
    killCounts.get.map { kills =>
      val previous = previousKillers.getOrElse(mutant, Set.empty[String])
      testFiles.sortBy(file =>
        (
          !previous.contains(file.fullyQualifiedName),
          -kills.getOrElse(file.fullyQualifiedName, 0),
          file.duration.fold(Long.MaxValue)(_.toNanos)
        )
      )
    }

  /** Counts a kill for each test file whose tests killed the mutant */
  def recordKill(result: MutantResult, testFiles: Seq[TestFile]): IO[Unit] = {
    val killers = CoveringTestOrder.killingTestFiles(result, testFiles)
    IO.whenA(killers.nonEmpty)(killCounts.update(kills => killers.foldLeft(kills)(CoveringTestOrder.addKill)))
  }
}

object CoveringTestOrder {

  def apply(previousReport: Option[MutationTestResult[Json]]): IO[CoveringTestOrder] =
    Ref[IO]
      .of(Map.empty[String, Int])
      .map(new CoveringTestOrder(previousReport.fold(Map.empty[MutantKey, Set[String]])(previousKillers), _))

  /** Reads the previous report, when one is configured. A report that is not there is no error (a first run has none);
    * one that does not parse is.
    */
  def readPreviousReport(path: Option[Path])(implicit log: Logger): IO[Option[MutationTestResult[Json]]] =
    path.flatTraverse { reportPath =>
      Files[IO]
        .exists(reportPath)
        .ifM(
          Files[IO]
            .readUtf8(reportPath)
            .compile
            .string
            .flatMap(text => IO.fromEither(decodeReport(text)))
            .flatTap(_ => IO(log.info(s"Running each mutant's killing test file of $reportPath first")))
            .map(_.some),
          IO(log.info(s"No previous report at $reportPath: each mutant's covering test files run without it")).as(none)
        )
    }

  private def decodeReport(text: String): Either[io.circe.Error, MutationTestResult[Json]] = {
    import mutationtesting.circe.*
    io.circe.parser.decode[MutationTestResult[Json]](text)
  }

  /** The test files whose tests killed each mutant of the report, by the mutant's key */
  def previousKillers(report: MutationTestResult[Json]): Map[MutantKey, Set[String]] = {
    val testFileOfTest: Map[String, String] = report.testFiles.toList
      .flatMap(_.toList)
      .flatMap { case (fileName, testFile) =>
        testFile.tests.map(_.id -> testFileName(fileName))
      }
      .toMap
    report.files.toList.flatMap { case (file, result) =>
      result.mutants
        .filter(_.status == MutantStatus.Killed)
        .flatMap(mutant =>
          mutant.killedBy
            .map(_.flatMap(testFileOfTest.get).toSet)
            .filter(_.nonEmpty)
            .map(MutantKey(file, mutant.mutatorName, mutant.replacement, mutant.location) -> _)
        )
    }.toMap
  }

  /** A report names a test file `a/b/CSpec.scala` for the test file `a.b.CSpec` (see `MutantRunner`) */
  private def testFileName(reportFileName: String): String = reportFileName.stripSuffix(".scala").replace('/', '.')

  private def killingTestFiles(result: MutantResult, testFiles: Seq[TestFile]): Seq[String] =
    result.killedBy.toList.flatMap { killedBy =>
      val ids = killedBy.toSet
      testFiles.filter(_.definitions.exists(test => ids.contains(test.id.toString))).map(_.fullyQualifiedName).distinct
    }

  private def addKill(kills: Map[String, Int], testFile: String): Map[String, Int] =
    kills.updated(testFile, kills.getOrElse(testFile, 0) + 1)
}
