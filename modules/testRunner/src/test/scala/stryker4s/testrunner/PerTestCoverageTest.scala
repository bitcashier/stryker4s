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
  private val sharedStateSuite = classOf[SharedStateFixtureSuite].getName
  private val orderedSuite = classOf[OrderDependentFixtureSuite].getName

  private val context = TestProcessContext(
    Seq(
      TestGroup(
        "org.scalatest.tools.Framework",
        Seq(perTestSuite, sharedStateSuite, orderedSuite).map(name =>
          TaskDefinition(name, scalaTestSuite, explicitlySpecified = false, Seq(SuiteSelector()))
        ),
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

  test("per test, a test reading what an earlier test of its file left behind covers what it would run alone") {
    val coverage = coverageOf(CoverageAnalysis.PER_TEST)

    assertEquals(
      coverage(PerTestFixtures.InMemo),
      Set((sharedStateSuite, Seq("fills the memo"), true), (sharedStateSuite, Seq("reads the memo"), true))
    )
  }

  test("per test, a file whose tests fail run alone is covered whole, and the run still succeeds") {
    val coverage = coverageOf(CoverageAnalysis.PER_TEST)

    assertEquals(
      coverage(PerTestFixtures.InOrdered).map { case (file, _, single) => (file, single) },
      Set((orderedSuite, false))
    )
  }

  test("a mutant's run of the tests that cover a memo, run alone, kills it as the whole file does") {
    val runner = new SbtTestInterfaceRunner(context)

    val reading =
      runner.runMutation(
        MutantId(PerTestFixtures.InMemo),
        Seq(sharedStateSuite),
        Map(sharedStateSuite -> Seq("reads the memo"))
      )
    val whole = runner.runMutation(MutantId(PerTestFixtures.InMemo), Seq(sharedStateSuite))

    assertEquals((reading.status, reading.failedTests.map(_.name)), (Status.Failure, Seq("reads the memo")))
    assertEquals((whole.status, whole.failedTests.map(_.name)), (Status.Failure, Seq("reads the memo")))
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
  val InMemo = 105
  val InOrdered = 106
}

/** A memo filled by the first test that asks and read by the next: the second test never runs the memo's code once the
  * first has, so only running it alone shows that it relies on it.
  */
class SharedStateFixtureSuite extends AnyFunSuite {
  private val memo = new java.util.concurrent.atomic.AtomicReference[Option[Int]](None)
  private def computed(): Int = memo.get.getOrElse {
    stryker4s.coverage.coverMutant(PerTestFixtures.InMemo)
    val value = if (stryker4s.activeMutation == PerTestFixtures.InMemo) 2 else 1
    memo.set(Some(value))
    value
  }
  test("fills the memo")(assert(computed() > 0))
  test("reads the memo")(assert(computed() == 1))
}

/** A test that passes only after the one before it ran in the same instance */
class OrderDependentFixtureSuite extends AnyFunSuite {
  private val ready = new java.util.concurrent.atomic.AtomicBoolean()
  test("sets up") {
    stryker4s.coverage.coverMutant(PerTestFixtures.InOrdered)
    ready.set(true)
  }
  test("relies on it")(assert(ready.get))
}

class PerTestFixtureSuite extends AnyFunSuite with BeforeAndAfterAll {
  test("first")(stryker4s.coverage.coverMutant(PerTestFixtures.InFirst))
  test("second") {
    stryker4s.coverage.coverMutant(PerTestFixtures.InSecond)
    assert(stryker4s.activeMutation != PerTestFixtures.InSecond)
  }
  override def afterAll(): Unit = stryker4s.coverage.coverMutant(PerTestFixtures.InAfterAll)
}
