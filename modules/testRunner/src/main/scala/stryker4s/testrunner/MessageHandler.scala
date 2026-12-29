package stryker4s.testrunner

import sbt.testing.Status
import stryker4s.coverage.{collectCoverage, timed}
import stryker4s.testrunner.api.*

import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

trait MessageHandler {
  def handleMessage(req: Request): Response
}

final class TestRunnerMessageHandler() extends MessageHandler {
  private var testRunner: SbtTestInterfaceRunner = null

  def handleMessage(req: Request): Response =
    req match {
      case StartTestRun(mutantId, testFileNames, selectedTests) =>
        try {
          val result =
            testRunner.runMutation(mutantId, testFileNames, selectedTests.map { case (k, v) => k -> v.names })
          toTestResult(result)
        } catch {
          case NonFatal(e) => ErrorDuringTestRun.of(e.toString())
        }

      case StartInitialTestRun(testFileNames, coverageAnalysis) =>
        val ((duration, result), report) = collectCoverage {
          timed {
            testRunner.initialTestRun(testFileNames, coverageAnalysis)
          }
        }
        toInitialTestResult(result, report, duration)
      case testContext: TestProcessContext =>
        testRunner = new SbtTestInterfaceRunner(testContext)
        println("Set up testContext")
        SetupTestContextSuccessful()
      case Request.Empty => throw new MatchError(req)
    }

  def toTestResult(result: TestRunResult): Response =
    if (result.status == Status.Success) TestsSuccessful.of(result.testsCompleted)
    else TestsUnsuccessful.of(result.testsCompleted, failedTests = result.failedTests)

  def toInitialTestResult(result: TestRunResult, coverage: CoverageTestNameMap, duration: FiniteDuration): Response =
    CoverageTestRunResult.of(
      result.status == Status.Success,
      withDurations(coverage, result),
      duration,
      result.failedTests
    )

  /** Each test file of the coverage with how long it took in the run; a single test keeps its own time, when its
    * framework reported one
    */
  private def withDurations(coverage: CoverageTestNameMap, result: TestRunResult): CoverageTestNameMap =
    coverage.copy(testFiles = coverage.testFiles.map { case (id, testFile) =>
      val fileDuration = result.testFileDurations.get(testFile.fullyQualifiedName)
      id -> testFile.copy(duration = if (testFile.singleTest) testFile.duration.orElse(fileDuration) else fileDuration)
    })

}
