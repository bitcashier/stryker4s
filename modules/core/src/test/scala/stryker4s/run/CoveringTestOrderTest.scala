package stryker4s.run

import cats.effect.IO
import fs2.io.file.Files
import io.circe.Json
import mutationtesting.*
import stryker4s.testkit.{LogMatchers, Stryker4sIOSuite}
import stryker4s.testrunner.api.{TestDefinition as ApiTestDefinition, TestDefinitionId, TestFile as ApiTestFile}

import scala.concurrent.duration.*

class CoveringTestOrderTest extends Stryker4sIOSuite with LogMatchers {

  private val location = Location(Position(3, 4), Position(3, 9))
  private val mutant = MutantKey("src/main/scala/Foo.scala", "EqualityOperator", "!=", location)
  private val otherMutant = MutantKey("src/main/scala/Foo.scala", "EqualityOperator", "==", location)

  private val slow = ApiTestFile("a.SlowSpec", Seq(ApiTestDefinition(TestDefinitionId(0), "slow")), Some(9.seconds))
  private val medium =
    ApiTestFile("a.MediumSpec", Seq(ApiTestDefinition(TestDefinitionId(1), "medium")), Some(5.seconds))
  private val fast = ApiTestFile("a.FastSpec", Seq(ApiTestDefinition(TestDefinitionId(2), "fast")), Some(1.second))
  private val untimed = ApiTestFile("a.UntimedSpec", Seq(ApiTestDefinition(TestDefinitionId(3), "untimed")), None)

  private def killedBy(testFile: ApiTestFile): MutantResult =
    MutantResult(
      "1",
      "EqualityOperator",
      "!=",
      location,
      MutantStatus.Killed,
      killedBy = Some(testFile.definitions.map(_.id.toString))
    )

  /** A previous report in which the mutant was killed by a test of `a.SlowSpec` */
  private val previousReport: MutationTestResult[Json] = MutationTestResult(
    thresholds = Thresholds(80, 60),
    files = Map(
      "src/main/scala/Foo.scala" -> FileResult(
        "",
        Seq(MutantResult("7", "EqualityOperator", "!=", location, MutantStatus.Killed, killedBy = Some(Seq("40"))))
      )
    ),
    testFiles = Some(Map("a/SlowSpec.scala" -> TestFile(Seq(TestDefinition("40", "slow", None)))))
  )

  test("covering test files run fastest first, untimed last") {
    CoveringTestOrder(None)
      .flatMap(_.order(mutant, Seq(untimed, slow, fast, medium)))
      .assertEquals(Seq(fast, medium, slow, untimed))
  }

  test("the test file that killed the mutant in the previous report runs first") {
    CoveringTestOrder(Some(previousReport))
      .flatMap(_.order(mutant, Seq(fast, medium, slow)))
      .assertEquals(Seq(slow, fast, medium))
  }

  test("the previous report's killer goes first only for the mutant it killed") {
    CoveringTestOrder(Some(previousReport))
      .flatMap(_.order(otherMutant, Seq(slow, medium, fast)))
      .assertEquals(Seq(fast, medium, slow))
  }

  test("a test file that killed more mutants in this run runs before a faster one") {
    for {
      order <- CoveringTestOrder(None)
      _ <- order.recordKill(killedBy(medium), Seq(fast, medium))
      ordered <- order.order(otherMutant, Seq(slow, fast, medium))
    } yield assertEquals(ordered, Seq(medium, fast, slow))
  }

  test("a survivor counts no kill") {
    for {
      order <- CoveringTestOrder(None)
      _ <- order.recordKill(killedBy(medium).copy(status = MutantStatus.Survived, killedBy = None), Seq(fast, medium))
      ordered <- order.order(otherMutant, Seq(slow, fast, medium))
    } yield assertEquals(ordered, Seq(fast, medium, slow))
  }

  test("readPreviousReport reads a report the json reporter wrote") {
    Files[IO].tempFile.use { path =>
      val json = {
        import io.circe.syntax.*
        import mutationtesting.circe.*
        previousReport.asJson.noSpaces
      }
      fs2.Stream.emit(json).through(Files[IO].writeUtf8(path)).compile.drain *>
        CoveringTestOrder
          .readPreviousReport(Some(path))
          .map(report =>
            assertEquals(report.map(CoveringTestOrder.previousKillers), Some(Map(mutant -> Set("a.SlowSpec"))))
          )
    }
  }

  test("readPreviousReport reads nothing when the report is not there") {
    Files[IO].tempDirectory.use { dir =>
      CoveringTestOrder.readPreviousReport(Some(dir / "report.json")).assertEquals(None)
    }
  }

  test("readPreviousReport fails on a report that does not parse") {
    Files[IO].tempFile.use { path =>
      fs2.Stream.emit("{ not json").through(Files[IO].writeUtf8(path)).compile.drain *>
        CoveringTestOrder.readPreviousReport(Some(path)).attempt.map(result => assert(result.isLeft, result))
    }
  }
}
