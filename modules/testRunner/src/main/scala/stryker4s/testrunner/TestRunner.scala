package stryker4s.testrunner

import sbt.testing.{Event, EventHandler, Framework, Status, Task}
import stryker4s.model.MutantId
import stryker4s.testrunner.api.*

import java.io.{PrintWriter, StringWriter}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.annotation.tailrec
import scala.concurrent.duration.{Duration, FiniteDuration}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

sealed trait TestRunner {
  def runMutation(
      mutantId: MutantId,
      testFileNames: Seq[String],
      selectedTests: Map[String, Seq[String]] = Map.empty
  ): TestRunResult
  def initialTestRun(
      testFileNames: Seq[String],
      coverageAnalysis: CoverageAnalysis = CoverageAnalysis.PER_TEST_FILE
  ): TestRunResult
}

/** The result of one test run. `testFileDurations` is how long each test file (suite) took, by fully qualified name:
  * the summed time of its tasks, measured where coverage switches to it (`setActiveTest`).
  */
private[stryker4s] case class TestRunResult(
    status: Status,
    testsCompleted: Int,
    failedTests: Seq[FailedTestDefinition],
    testFileDurations: Map[String, FiniteDuration] = Map.empty
)

class SbtTestInterfaceRunner(context: TestProcessContext) extends TestRunner with TestInterfaceMapper {

  private val classLoader = getClass().getClassLoader()

  /** Create a new Test framework instance, create task definitions (filtered for coverage), and runs the tests for a
    * mutation (or the initial test-run when `mutation` is `None`).
    */
  private def runTestFunction(
      mutation: Option[MutantId],
      selection: TestSelection,
      coverageAnalysis: CoverageAnalysis
  ): TestRunResult = {
    val testsCompleted = new AtomicInteger(0)
    val statusRef = new AtomicReference[Status](Status.Success)
    val failedTestsRef = new AtomicReference[Seq[FailedTestDefinition]](Vector.empty)
    val durations = new ConcurrentHashMap[String, java.lang.Long]()

    val definitionIds = new AtomicInteger(0)
    def eventHandler(testGroup: TestGroup): EventHandler = mutation match {
      case Some(_) => new MutantRunEventHandler(statusRef, testsCompleted, failedTestsRef)
      case None    =>
        val perTest = coverageAnalysis.isPerTest && SbtTestInterfaceRunner.reportsEachTest(testGroup.frameworkClass)
        new InitialTestRunEventHandler(statusRef, failedTestsRef, definitionIds, perTest)
    }

    mutation.foreach(mutantId => stryker4s.activeMutation = mutantId.value)

    selection.groups(context.testGroups).foreach { case (testGroup, taskDefs) =>
      // Skip running if another test group has already failed
      if (statusRef.get() != Status.Failure && statusRef.get() != Status.Error) {
        val RunnerOptions(args, remoteArgs) = testGroup.runnerOptions
        val framework =
          classLoader.loadClass(testGroup.frameworkClass).getConstructor().newInstance().asInstanceOf[Framework]
        val runner = framework.runner(args.toArray, remoteArgs.toArray, classLoader)
        try
          if (mutation.isEmpty && isolatesTests(coverageAnalysis, testGroup))
            taskDefs.foreach { taskDef =>
              val isolated = new IsolatedTests(runner, durations, definitionIds)
              isolated.run(taskDef, statusRef, failedTestsRef)
            }
          else {
            val tasks = runner.tasks(taskDefs.map(toSbtTaskDef).toArray)
            val _ = runTests(tasks.toIndexedSeq, statusRef, eventHandler(testGroup), durations)
          }
        finally {
          // Signal the framework that the run is done so it can release any (background) resources it allocated.
          val doneMessage = runner.done()
          if (doneMessage.nonEmpty) println(doneMessage)
        }
      }
    }

    TestRunResult(
      statusRef.get(),
      testsCompleted.get(),
      failedTestsRef.get(),
      durations.asScala.map { case (name, nanos) => name -> Duration.fromNanos(nanos.longValue()) }.toMap
    )
  }

  /** Runs the given test files in the order given: the test groups in the order of their first file named, the files of
    * a group in the order named.
    */
  override def runMutation(
      mutantId: MutantId,
      testFileNames: Seq[String],
      selectedTests: Map[String, Seq[String]]
  ): TestRunResult =
    runTestFunction(
      Some(mutantId),
      TestSelection.InOrder(testFileNames, selectedTests),
      CoverageAnalysis.PER_TEST_FILE
    )

  /** Runs the given test files (every one when none is named) in the order they were discovered.
    */
  override def initialTestRun(testFileNames: Seq[String], coverageAnalysis: CoverageAnalysis): TestRunResult =
    runTestFunction(
      None,
      if (testFileNames.isEmpty) TestSelection.All else TestSelection.InDiscoveryOrder(testFileNames.toSet),
      coverageAnalysis
    )

  private def runTests(
      testTasks: Seq[Task],
      status: AtomicReference[Status],
      eventHandler: EventHandler,
      durations: ConcurrentHashMap[String, java.lang.Long]
  ): sbt.testing.Status = {

    @tailrec
    def runTasks(testTasks: Seq[Task]): sbt.testing.Status = {
      val newTasks = testTasks.flatMap(task =>
        status.get() match {
          // Fail early
          case Status.Failure => Array.empty[Task]
          case Status.Error   => Array.empty[Task]
          case _              =>
            val testFileName = task.taskDef().fullyQualifiedName()
            stryker4s.coverage.setActiveTest(testFileName)
            val start = System.nanoTime()
            try task.execute(eventHandler, Array.empty)
            finally {
              val elapsed = java.lang.Long.valueOf(System.nanoTime() - start)
              val _ =
                durations.merge(testFileName, elapsed, (a, b) => java.lang.Long.valueOf(a.longValue + b.longValue))
            }
        }
      )
      if (newTasks.nonEmpty) runTasks(newTasks)
      else status.get()
    }

    runTasks(testTasks)
  }

  private def isolatesTests(coverageAnalysis: CoverageAnalysis, testGroup: TestGroup): Boolean =
    coverageAnalysis.isPerTest && SbtTestInterfaceRunner.reportsEachTest(testGroup.frameworkClass)

  /** Per-test coverage of one test file, each test run ALONE: its own task, so its own instance of the suite. A test
    * that reads what an earlier test of its file left in the suite (a memo, a lazy fixture) runs that code itself, so
    * its coverage is what it relies on when a mutant's run selects it without the tests before it. A file whose tests
    * do not pass alone (one relies on another having run), or whose tests can not be listed, runs whole instead and is
    * covered as a whole file.
    */
  final private class IsolatedTests(
      runner: sbt.testing.Runner,
      durations: ConcurrentHashMap[String, java.lang.Long],
      definitionIds: AtomicInteger
  ) {
    def run(
        taskDef: TaskDefinition,
        status: AtomicReference[Status],
        failedTests: AtomicReference[Seq[FailedTestDefinition]]
    ): Unit = {
      val name = taskDef.fullyQualifiedName
      val names = stryker4s.coverage.unattributed(SuiteTests.namesOf(name, classLoader))
      names.filter(_.nonEmpty) match {
        case Some(tests) =>
          val aloneStatus = new AtomicReference[Status](Status.Success)
          val aloneHandler =
            new InitialTestRunEventHandler(aloneStatus, new AtomicReference(Vector.empty), definitionIds, true)
          val alone = tests.map(test => toSbtTaskDef(taskDef.copy(selectors = Seq(TestSelector.of(test)))))
          val _ = runTests(runner.tasks(alone.toArray).toIndexedSeq, aloneStatus, aloneHandler, durations)
          if (isFailure(aloneStatus.get())) {
            stryker4s.coverage.coverWholeFile(name)
            val _ = durations.remove(name)
            whole(taskDef, status, failedTests)
          }
        case None => whole(taskDef, status, failedTests)
      }
    }

    private def whole(
        taskDef: TaskDefinition,
        status: AtomicReference[Status],
        failedTests: AtomicReference[Seq[FailedTestDefinition]]
    ): Unit = {
      val handler = new InitialTestRunEventHandler(status, failedTests, definitionIds, false)
      val _ = runTests(runner.tasks(Array(toSbtTaskDef(taskDef))).toIndexedSeq, status, handler, durations)
    }
  }

  /** Names each test that ends in the active test file. `perTest`: a test that a `TestSelector` names also closes its
    * own coverage entry (`coverage.closeActiveTest`), so what ran since the test before it is the test's alone.
    */
  class InitialTestRunEventHandler(
      status: AtomicReference[Status],
      failedTestsRef: AtomicReference[Seq[FailedTestDefinition]],
      testDefinitionIds: AtomicInteger,
      perTest: Boolean
  ) extends EventHandler {
    override def handle(event: Event) = {
      val td = TestDefinition.of(TestDefinitionId(testDefinitionIds.getAndIncrement()), testNameFromEvent(event))
      event.selector() match {
        case _: sbt.testing.TestSelector if perTest =>
          stryker4s.coverage.closeActiveTest(td)
        case _ => stryker4s.coverage.appendDefinitionToActiveTest(td)
      }
      // Named in the report of a failed initial test run
      if (isFailure(event.status())) {
        failedTestsRef.updateAndGet(_ :+ failedTest(event))
        ()
      }
      status.updateAndGet(old => combineStatus(old, event.status()))
      ()
    }

  }

  class MutantRunEventHandler(
      status: AtomicReference[Status],
      testsCompleted: AtomicInteger,
      failedTestIdsRef: AtomicReference[Seq[FailedTestDefinition]]
  ) extends EventHandler {
    override def handle(event: Event) = {
      val testName = testNameFromEvent(event)
      testsCompleted.incrementAndGet()
      if (event.status() != Status.Success) {
        println(s"Test unsuccessful: $testName status ${event.status()} with ${event.throwable()}")

        // Re-throw Fatal exceptions to restart the testrunner
        if (event.throwable().isDefined()) {
          val t = event.throwable().get()
          if (!NonFatal(t)) {
            println(s"Fatal exception reported by testrunner. Re-throwing $t")
            throw t
          }
        }
        failedTestIdsRef.updateAndGet(_ :+ failedTest(event))
        ()
      }

      status.updateAndGet(old => combineStatus(old, event.status()))
      ()
    }
  }

  // The statuses that fail a run (see `combineStatus`)
  private def isFailure(status: Status): Boolean = status == Status.Failure || status == Status.Error

  private def failedTest(event: Event): FailedTestDefinition =
    FailedTestDefinition.of(
      fullyQualifiedName = event.fullyQualifiedName,
      name = testNameFromEvent(event),
      message = toOption(event.throwable()).map(throwableToString)
    )

  /** Gets the stack trace from a Throwable as a String, including suppressed and cause exceptions.
    *
    * @see
    *   https://commons.apache.org/proper/commons-lang/apidocs/src-html/org/apache/commons/lang3/exception/ExceptionUtils.html#line-463
    */
  private def throwableToString(throwable: Throwable): String = {
    val sw = new StringWriter()

    throwable.printStackTrace(new PrintWriter(sw, true))
    sw.toString()
  }
}

object SbtTestInterfaceRunner {

  /** The frameworks whose test ends are reported in the test's own thread, one test after the other, and that run the
    * tests `TestSelector`s name: per-test coverage is recorded for their test files alone.
    */
  val PerTestFrameworks: Set[String] = Set("org.scalatest.tools.Framework")

  def reportsEachTest(frameworkClass: String): Boolean = PerTestFrameworks.contains(frameworkClass)

  implicit final class CoverageAnalysisOps(private val analysis: CoverageAnalysis) extends AnyVal {
    def isPerTest: Boolean = analysis == CoverageAnalysis.PER_TEST
  }
}

/** Which test files a run runs, and in which order. */
sealed private[testrunner] trait TestSelection {

  /** The test groups to run with their task definitions to run, in the order to run them; no group without one. */
  def groups(testGroups: Seq[TestGroup]): Seq[(TestGroup, Seq[TaskDefinition])]
}

private[testrunner] object TestSelection {

  /** Every test file, in the order they were discovered. */
  case object All extends TestSelection {
    def groups(testGroups: Seq[TestGroup]) = testGroups.map(group => group -> group.taskDefs).filter(_._2.nonEmpty)
  }

  /** The named test files, in the order they were discovered. */
  final case class InDiscoveryOrder(testFileNames: Set[String]) extends TestSelection {
    def groups(testGroups: Seq[TestGroup]) =
      testGroups
        .map(group => group -> group.taskDefs.filter(taskDef => testFileNames.contains(taskDef.fullyQualifiedName)))
        .filter(_._2.nonEmpty)
  }

  /** The named test files, in the order named: a test group runs as a whole (one framework runner), so the groups go in
    * the order of their first file named. A file with `selectedTests` runs only those tests, a `TestSelector` each.
    */
  final case class InOrder(testFileNames: Seq[String], selectedTests: Map[String, Seq[String]] = Map.empty)
      extends TestSelection {
    def groups(testGroups: Seq[TestGroup]) = {
      val rank = testFileNames.zipWithIndex.reverse.toMap
      testGroups
        .map(group =>
          group -> group.taskDefs
            .filter(taskDef => rank.contains(taskDef.fullyQualifiedName))
            .sortBy(taskDef => rank(taskDef.fullyQualifiedName))
            .map(taskDef => selectedTests.get(taskDef.fullyQualifiedName).fold(taskDef)(selecting(taskDef, _)))
        )
        .filter(_._2.nonEmpty)
        .sortBy { case (_, taskDefs) => rank(taskDefs.head.fullyQualifiedName) }
    }
  }

  private def selecting(taskDef: TaskDefinition, testNames: Seq[String]): TaskDefinition =
    taskDef.copy(selectors = testNames.map(name => TestSelector.of(name)))
}

/** The tests of a ScalaTest suite, read off an instance of it, for running each alone; none for a suite that is not
  * one, holds nested suites, or can not be made (no no-argument constructor, a constructor that throws).
  */
private[testrunner] object SuiteTests {
  def namesOf(className: String, loader: ClassLoader): Option[Seq[String]] =
    try {
      val suiteClass = loader.loadClass("org.scalatest.Suite")
      val testClass = loader.loadClass(className)
      if (!suiteClass.isAssignableFrom(testClass)) None
      else {
        val suite = testClass.getDeclaredConstructor().newInstance()
        val nested = suiteClass.getMethod("nestedSuites").invoke(suite).asInstanceOf[scala.collection.Iterable[Any]]
        if (nested.nonEmpty) None
        else Some(suiteClass.getMethod("testNames").invoke(suite).asInstanceOf[scala.collection.Set[String]].toList)
      }
    } catch { case NonFatal(_) => None }
}
