package stryker4s.testrunner

import sbt.testing.Status
import stryker4s.model.MutantId
import stryker4s.testrunner.api.*

import scala.concurrent.duration.*

/** Runs the fixture suites below through munit's own test framework, as the forked test-runner does. */
class SbtTestInterfaceRunnerTest extends munit.FunSuite {

  private val fast = classOf[FastFixtureSuite].getName
  private val slow = classOf[SlowFixtureSuite].getName
  private val other = classOf[OtherFixtureSuite].getName

  private val munitSuite = SubclassFingerprint(isModule = false, "munit.Suite", requireNoArgConstructor = true)

  private def taskDef(name: String) = TaskDefinition(name, munitSuite, explicitlySpecified = false, Seq.empty)

  // The suites in the order they were discovered
  private val context =
    TestProcessContext(Seq(TestGroup("munit.Framework", Seq(fast, slow, other).map(taskDef), RunnerOptions())))
  private val runner = new SbtTestInterfaceRunner(context)

  override def afterEach(context: AfterEach): Unit = stryker4s.activeMutation = -1

  test("the initial test run times each suite") {
    val result = runner.initialTestRun(Seq.empty)

    assertEquals(result.status, Status.Success)
    assertEquals(result.testFileDurations.keySet, Set(fast, slow, other))
    assert(result.testFileDurations(slow) >= SlowFixtureSuite.Sleep, result.testFileDurations)
    assert(result.testFileDurations(fast) < result.testFileDurations(slow), result.testFileDurations)
  }

  test("the initial test run reports each test file with its duration") {
    val handler = new TestRunnerMessageHandler()
    val _ = handler.handleMessage(context)

    handler.handleMessage(StartInitialTestRun(Seq.empty)) match {
      case result: CoverageTestRunResult =>
        val durations =
          result.coverageTestNameMap.testFiles.values.map(file => file.fullyQualifiedName -> file.duration).toMap
        assertEquals(durations.keySet, Set(fast, slow, other))
        assert(durations(slow).exists(_ >= SlowFixtureSuite.Sleep), durations)
      case other => fail(s"Expected a CoverageTestRunResult, got $other")
    }
  }

  test("an initial test run given suites runs only those") {
    val result = runner.initialTestRun(Seq(other, fast))

    assertEquals(result.status, Status.Success)
    assertEquals(result.testFileDurations.keySet, Set(fast, other))
  }

  test("a mutant's suites run in the order given, not the order they were discovered") {
    // Every fixture suite fails for this mutant, and a run stops at the first suite that fails
    val result = runner.runMutation(FixtureSuites.KilledByAll, Seq(other, slow, fast))

    assertEquals(result.status, Status.Failure)
    assertEquals(result.failedTests.map(_.name), Seq(s"$other.other"))
  }

  test("a mutant's suites run in the order given across test groups") {
    val twoGroups = new SbtTestInterfaceRunner(
      TestProcessContext(
        Seq(
          TestGroup("munit.Framework", Seq(taskDef(fast)), RunnerOptions()),
          TestGroup("munit.Framework", Seq(taskDef(other)), RunnerOptions())
        )
      )
    )

    val result = twoGroups.runMutation(FixtureSuites.KilledByAll, Seq(other, fast))

    assertEquals(result.failedTests.map(_.name), Seq(s"$other.other"))
  }
}

object FixtureSuites {

  /** The mutant every fixture suite fails for; with none active they pass, so the module's own test run passes them */
  val KilledByAll = MutantId(7)

  def failIfKilled(): Unit = if (stryker4s.activeMutation == KilledByAll.value) throw new AssertionError("killed")
}

class FastFixtureSuite extends munit.FunSuite {
  test("fast")(FixtureSuites.failIfKilled())
}

object SlowFixtureSuite {
  val Sleep: FiniteDuration = 150.millis
}

class SlowFixtureSuite extends munit.FunSuite {
  test("slow") {
    Thread.sleep(SlowFixtureSuite.Sleep.toMillis)
    FixtureSuites.failIfKilled()
  }
}

class OtherFixtureSuite extends munit.FunSuite {
  test("other") {
    stryker4s.coverage.coverMutant(PerTestFixtures.InMunit)
    FixtureSuites.failIfKilled()
  }
}
