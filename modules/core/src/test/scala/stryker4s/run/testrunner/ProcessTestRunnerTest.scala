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
          case StartInitialTestRun(testFileNames, _) =>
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

/** `coverage-analysis` perTest: the test-runner reports single tests as entries of their own; a mutant covered only by
  * single tests runs just those, one covered by a whole-file entry (afterAll) runs the whole file.
  */
class ProcessTestRunnerPerTestTest extends Stryker4sIOSuite with stryker4s.testutil.TestData {

  private def test(id: Int, name: String) = TestDefinition(TestDefinitionId(id), name)
  private val first = TestFile("ASpec", Seq(test(0, "first")), Some(1.second), singleTest = true)
  private val second = TestFile("ASpec", Seq(test(1, "second")), Some(2.seconds), singleTest = true)
  private val afterAll = TestFile("ASpec", Seq.empty, Some(5.seconds))
  private val other = TestFile("BSpec", Seq(test(2, "other")), Some(1.second))

  private val coverage = CoverageTestNameMap(
    Map(TestFileId(0) -> first, TestFileId(1) -> second, TestFileId(2) -> afterAll, TestFileId(3) -> other),
    Map(
      MutantId(1) -> TestFileIds(Seq(TestFileId(1))),
      MutantId(2) -> TestFileIds(Seq(TestFileId(0), TestFileId(1), TestFileId(3))),
      MutantId(3) -> TestFileIds(Seq(TestFileId(2)))
    )
  )

  /** Answers every initial test run with `coverage` and every mutant run as passing, recording the requests */
  private def connection: IO[(Ref[IO, List[Request]], TestRunnerConnection)] =
    Ref[IO].of(List.empty[Request]).map { requests =>
      requests -> new TestRunnerConnection {
        def sendMessage(request: Request): IO[Response] = requests.update(_ :+ request) *> (request match {
          case _: StartInitialTestRun => IO.pure(CoverageTestRunResult(true, coverage, 3.seconds))
          case _: StartTestRun        => IO.pure(TestsSuccessful(1))
          case other                  => IO.raiseError(new IllegalArgumentException(s"Unexpected request $other"))
        })
      }
    }

  test(
    "per test, a mutant covered by single tests is covered by those tests alone, one past the last test by its file"
  ) {
    connection.flatMap { case (requests, conn) =>
      new ProcessTestRunner(conn, CoverageAnalysis.PER_TEST).initialTestRun().flatMap { result =>
        requests.get.map { asked =>
          assertEquals(
            asked.collect { case r: StartInitialTestRun => r.coverageAnalysis },
            List(CoverageAnalysis.PER_TEST, CoverageAnalysis.PER_TEST_FILE)
          )
          assertEquals(
            result.coveredMutants(MutantId(1)),
            Seq(TestFile("ASpec", Seq(test(1, "second")), Some(2.seconds), true))
          )
          assertEquals(
            result.coveredMutants(MutantId(2)),
            Seq(TestFile("ASpec", Seq(test(0, "first"), test(1, "second")), Some(3.seconds), true), other)
          )
          val wholeFile = TestFile("ASpec", Seq(test(0, "first"), test(1, "second")), Some(5.seconds))
          assertEquals(result.coveredMutants(MutantId(3)), Seq(wholeFile))
          assertEquals(result.testNames, Seq(wholeFile, other)) // each file once, for the report's test files
        }
      }
    }
  }

  test("a mutant's run names the single tests to run of a file, and runs a whole-file entry whole") {
    val single = TestFile("ASpec", Seq(test(1, "second")), Some(2.seconds), singleTest = true)
    connection.flatMap { case (requests, conn) =>
      new ProcessTestRunner(conn, CoverageAnalysis.PER_TEST).runMutant(createMutant, Seq(single, other)).flatMap {
        result =>
          requests.get.map { asked =>
            assertEquals(
              asked,
              List(StartTestRun(MutantId(0), Seq("ASpec", "BSpec"), Map("ASpec" -> TestNames(Seq("second")))))
            )
            assertEquals(result.coveredBy, Some(Seq("1", "2")))
          }
      }
    }
  }

  test("per test file, the default, the coverage is the test-runner's as it reported it") {
    connection.flatMap { case (_, conn) =>
      new ProcessTestRunner(conn).initialTestRun().map { result =>
        assertEquals(result.coveredMutants(MutantId(1)), Seq(second))
        assertEquals(result.testNames, coverage.testFiles.values.toSeq)
      }
    }
  }
}
