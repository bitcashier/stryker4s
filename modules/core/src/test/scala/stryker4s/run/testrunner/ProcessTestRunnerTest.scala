package stryker4s.run.testrunner

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import fs2.io.file.Path
import fs2.text.utf8
import stryker4s.config.Config
import stryker4s.model.MutantId
import stryker4s.testkit.Stryker4sIOSuite
import stryker4s.testrunner.api.*

import scala.concurrent.duration.*

class ProcessTestRunnerTest extends Stryker4sIOSuite {

  implicit val config: Config = Config.default

  val javaBin = (Path(sys.props("java.home")) / "bin" / "java").toString

  test("testRunnerProcess starts the process with the given environment variables") {
    // The JVM announces JAVA_TOOL_OPTIONS on stderr when it finds it in its environment
    val envVars = Map("JAVA_TOOL_OPTIONS" -> "-Dstryker4s.env-check=true")

    ProcessTestRunner
      .testRunnerProcess(javaBin, List("-version"), envVars)
      .spawn[IO]
      .use(_.stderr.through(utf8.decode).compile.string)
      .asserting(stderr => assert(stderr.contains("Picked up JAVA_TOOL_OPTIONS: -Dstryker4s.env-check=true"), stderr))
  }
}

class ProcessTestRunnerInitialTestRunTest extends Stryker4sIOSuite {

  private val coveringTest = TestFile("CoveringSpec", Seq.empty, Some(2.seconds))
  private val otherTest = TestFile("OtherSpec", Seq.empty, Some(1.second))

  /** Answers each initial test run with the next coverage and records the test files each was asked to run */
  private def connection(coverages: CoverageTestNameMap*): IO[(Ref[IO, List[Seq[String]]], TestRunnerConnection)] =
    (Ref[IO].of(List.empty[Seq[String]]), Ref[IO].of(coverages.toList)).mapN { (requests, answers) =>
      requests -> new TestRunnerConnection {
        def sendMessage(request: Request): IO[Response] = request match {
          case StartInitialTestRun(testFileNames) =>
            requests.update(_ :+ testFileNames) *>
              answers.modify(left => (left.drop(1), left.head)).map(CoverageTestRunResult(true, _, 3.seconds))
          case other => IO.raiseError(new IllegalArgumentException(s"Unexpected request $other"))
        }
      }
    }

  test("the second initial test run runs only the test files that covered a mutant in the first") {
    val first = CoverageTestNameMap(
      Map(TestFileId(0) -> coveringTest, TestFileId(1) -> otherTest),
      Map(MutantId(1) -> TestFileIds(Seq(TestFileId(0))), MutantId(2) -> TestFileIds(Seq(TestFileId(0))))
    )
    // Mutant 2 is static: the second run does not cover it
    val second =
      CoverageTestNameMap(Map(TestFileId(0) -> coveringTest), Map(MutantId(1) -> TestFileIds(Seq(TestFileId(0)))))

    connection(first, second).flatMap { case (requests, conn) =>
      new ProcessTestRunner(conn).initialTestRun().flatMap { result =>
        requests.get.map { asked =>
          assertEquals(asked, List(Seq.empty, Seq("CoveringSpec")))
          assertEquals(result.staticMutants, Seq(MutantId(2)))
          assertEquals(result.coveredMutants.keySet, Set(MutantId(1)))
          assertEquals(result.coveredMutants(MutantId(1)).flatMap(_.duration), Seq(2.seconds))
          assertEquals(result.reportedDuration, Some(3.seconds))
        }
      }
    }
  }

  test("there is no second initial test run when the first covered no mutant") {
    val first = CoverageTestNameMap(Map(TestFileId(0) -> otherTest), Map.empty)

    connection(first).flatMap { case (requests, conn) =>
      new ProcessTestRunner(conn).initialTestRun().flatMap { result =>
        requests.get.map { asked =>
          assertEquals(asked, List(Seq.empty))
          assert(result.isSuccessful)
          assertEquals(result.staticMutants, Seq.empty)
        }
      }
    }
  }
}
