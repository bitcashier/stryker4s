package stryker4s.run.testrunner

import stryker4s.testrunner.api.{CoverageReport, TestFile, TestNames}

import scala.concurrent.duration.FiniteDuration

/** Per-test coverage (`coverage-analysis` perTest) as a mutant's run uses it. The test-runner reports a test file in
  * several entries: one per test that ended (`singleTest`, holding what ran since the test before it) and entries that
  * stand for the whole file (what ran after its last test, or a file whose framework reports no single tests).
  */
object PerTestCoverage {

  /** Each mutant's covering test files, one entry per file: the tests that covered it (`singleTest`, its tests' summed
    * time) when only single tests did, else the whole file with every test it ran.
    */
  def byMutant(report: CoverageReport, testFiles: Seq[TestFile]): CoverageReport = {
    val wholeFiles = merged(testFiles).map(file => file.fullyQualifiedName -> file).toMap
    CoverageReport(report.report.map { case (mutant, entries) => mutant -> covering(entries, wholeFiles) })
  }

  /** The test files of a run, each once with every test it ran and its whole time, in the order first reported */
  def merged(testFiles: Seq[TestFile]): Seq[TestFile] =
    grouped(testFiles).map { case (name, entries) =>
      val whole = entries.filterNot(_.singleTest)
      TestFile.of(
        name,
        entries.flatMap(_.definitions),
        whole.flatMap(_.duration).headOption.orElse(summed(entries)),
        singleTest = false
      )
    }

  /** The tests of each single-test file to run, by the file's name, for `StartTestRun.selectedTests` */
  def selectedTests(testsToRun: Seq[TestFile]): Map[String, TestNames] =
    testsToRun
      .filter(_.singleTest)
      .map(file => file.fullyQualifiedName -> TestNames.of(file.definitions.map(_.name)))
      .toMap

  private def covering(entries: Seq[TestFile], wholeFiles: Map[String, TestFile]): Seq[TestFile] =
    grouped(entries).map { case (name, ofFile) =>
      if (ofFile.forall(_.singleTest))
        TestFile.of(name, ofFile.flatMap(_.definitions), summed(ofFile), singleTest = true)
      else wholeFiles.getOrElse(name, TestFile.of(name, ofFile.flatMap(_.definitions), none, singleTest = false))
    }

  private def summed(entries: Seq[TestFile]): Option[FiniteDuration] =
    if (entries.nonEmpty && entries.forall(_.duration.isDefined)) entries.flatMap(_.duration).reduceOption(_ + _)
    else none

  private def none: Option[FiniteDuration] = Option.empty

  private def grouped(entries: Seq[TestFile]): Seq[(String, Seq[TestFile])] = {
    val order = entries.map(_.fullyQualifiedName).distinct
    val byName = entries.groupBy(_.fullyQualifiedName)
    order.map(name => name -> byName(name))
  }

}
