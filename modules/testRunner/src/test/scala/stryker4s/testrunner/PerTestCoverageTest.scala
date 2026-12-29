package stryker4s.testrunner

import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import sbt.testing.Status
import stryker4s.model.MutantId
import stryker4s.testrunner.api.*

/** Per-test coverage (`coverage-analysis` perTest) through ScalaTest's own sbt framework, as the forked test-runner
  * runs a user's suites: each test that ends closes what ran since the test before it, what runs after the last test
  * stays the file's, and a mutant's run runs only the tests named.
  */
class PerTestCoverageTest extends munit.FunSuite {

  private val scalaTestSuite =
    SubclassFingerprint(isModule = false, "org.scalatest.Suite", requireNoArgConstructor = true)
  private val munitSuite = SubclassFingerprint(isModule = false, "munit.Suite", requireNoArgConstructor = true)
  private val perTestSuite = classOf[PerTestFixtureSuite].getName
  private val munitFile = classOf[OtherFixtureSuite].getName

  private val context = TestProcessContext(
    Seq(
      TestGroup(
        "org.scalatest.tools.Framework",
        Seq(TaskDefinition(perTestSuite, scalaTestSuite, explicitlySpecified = false, Seq(SuiteSelector()))),
        RunnerOptions()
      ),
      TestGroup(
        "munit.Framework",
        Seq(TaskDefinition(munitFile, munitSuite, explicitlySpecified = false, Seq.empty)),
        RunnerOptions()
      )
    )
  )

  override def afterEach(context: AfterEach): Unit = stryker4s.activeMutation = -1

  /** Each covered mutant's entries: the file's name, the tests named and whether it is one test */
  private def coverageOf(analysis: CoverageAnalysis): Map[Int, Set[(String, Seq[String], Boolean)]] = {
    val handler = new TestRunnerMessageHandler()
    val _ = handler.handleMessage(context)
    handler.handleMessage(StartInitialTestRun(Seq.empty, analysis)) match {
      case result: CoverageTestRunResult =>
        assert(result.isSuccessful, result.failedTests)
        val files = result.coverageTestNameMap.testFiles
        result.coverageTestNameMap.testsByMutant.map { case (mutant, ids) =>
          mutant.value -> ids.testFileIds
            .map(files)
            .map(f => (f.fullyQualifiedName, f.definitions.map(_.name), f.singleTest))
            .toSet
        }
      case other => fail(s"Expected a CoverageTestRunResult, got $other")
    }
  }

  test("per test, a ScalaTest test covers what ran since the test before it, and afterAll stays the file's") {
    val coverage = coverageOf(CoverageAnalysis.PER_TEST)

    assertEquals(coverage(PerTestFixtures.InFirst), Set((perTestSuite, Seq("first"), true)))
    assertEquals(coverage(PerTestFixtures.InSecond), Set((perTestSuite, Seq("second"), true)))
    assertEquals(coverage(PerTestFixtures.InAfterAll), Set((perTestSuite, Seq.empty[String], false)))
  }

  test("per test, a framework with no per-test hook stays covered per test file") {
    val coverage = coverageOf(CoverageAnalysis.PER_TEST)

    assertEquals(coverage(PerTestFixtures.InMunit), Set((munitFile, Seq(s"$munitFile.other"), false)))
  }

  test("per test file, the default, a ScalaTest file covers every mutant its tests ran") {
    val coverage = coverageOf(CoverageAnalysis.PER_TEST_FILE)

    assertEquals(coverage(PerTestFixtures.InFirst), Set((perTestSuite, Seq("first", "second"), false)))
    assertEquals(coverage(PerTestFixtures.InSecond), coverage(PerTestFixtures.InFirst))
  }

  test("a mutant's run of selected tests runs only those") {
    val runner = new SbtTestInterfaceRunner(context)

    val other =
      runner.runMutation(MutantId(PerTestFixtures.InSecond), Seq(perTestSuite), Map(perTestSuite -> Seq("first")))
    val killing =
      runner.runMutation(MutantId(PerTestFixtures.InSecond), Seq(perTestSuite), Map(perTestSuite -> Seq("second")))
    val whole = runner.runMutation(MutantId(PerTestFixtures.InSecond), Seq(perTestSuite))

    assertEquals((other.status, other.testsCompleted), (Status.Success, 1))
    assertEquals((killing.status, killing.failedTests.map(_.name)), (Status.Failure, Seq("second")))
    assertEquals((whole.status, whole.testsCompleted), (Status.Failure, 2))
  }
}

object PerTestFixtures {
  val InFirst = 101
  val InSecond = 102
  val InAfterAll = 103
  val InMunit = 104
}

class PerTestFixtureSuite extends AnyFunSuite with BeforeAndAfterAll {
  test("first")(stryker4s.coverage.coverMutant(PerTestFixtures.InFirst))
  test("second") {
    stryker4s.coverage.coverMutant(PerTestFixtures.InSecond)
    assert(stryker4s.activeMutation != PerTestFixtures.InSecond)
  }
  override def afterAll(): Unit = stryker4s.coverage.coverMutant(PerTestFixtures.InAfterAll)
}
