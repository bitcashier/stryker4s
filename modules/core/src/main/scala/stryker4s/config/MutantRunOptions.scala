package stryker4s.config

import fs2.io.file.Path

/** How each mutant's test run is set up.
  *
  * @param timeoutScope
  *   what a mutant's timeout is measured from
  * @param previousReport
  *   a JSON report of an earlier run: each mutant it says was killed runs the test file that killed it first
  * @param coverageAnalysis
  *   whether a mutant's run runs the whole test files that covered it, or only the tests that did
  * @param mutantOrder
  *   the order the mutants are handed to the test-runners
  */
final case class MutantRunOptions(
    timeoutScope: TimeoutScope,
    previousReport: Option[Path],
    coverageAnalysis: CoverageAnalysis,
    mutantOrder: MutantOrder
)

/** The order the mutants are handed to the test-runners: it changes which runner tests which mutant and when, never
  * what a mutant's run decides.
  */
sealed trait MutantOrder

object MutantOrder {

  /** In the order they were found, file by file (the setting's name `source`, the default) */
  case object Source extends MutantOrder

  /** The longest expected first (the setting's name `longest-first`): by the initial test run's time of each mutant's
    * covering tests, a mutant without a time last, so a long one does not start last and leave the other runners idle
    * while it runs.
    */
  case object LongestFirst extends MutantOrder
}

/** How finely the initial test run records which tests cover a mutant, so a mutant's run runs only those. */
sealed trait CoverageAnalysis

object CoverageAnalysis {

  /** A mutant is covered by the test files that ran its code, and its run runs them whole (the setting's name
    * `perTestFile`, the default)
    */
  case object PerTestFile extends CoverageAnalysis

  /** A mutant is covered by the tests that ran its code, and its run runs only those, through `TestSelector`s (the
    * setting's name `perTest`, as Stryker JS names it). Recorded for ScalaTest's test files, whose framework reports
    * each test as it ends in the test's thread: what ran since the test before it ended is that test's. A test file of
    * any other framework, and what a file runs after its last test (`afterAll`), stay covered per test file. A test may
    * depend on what an earlier test of its file did: compare a run with it against one without before relying on it.
    */
  case object PerTest extends CoverageAnalysis
}

/** What a mutant's timeout is measured from: `timeout-factor` x that time + `timeout`. */
sealed trait TimeoutScope

object TimeoutScope {

  /** Every mutant: the initial test run's time (the setting's name `global`) */
  case object Global extends TimeoutScope

  /** Each mutant: the time its covering test files took in the initial test run (the setting's name `per-mutant`). A
    * test-runner process's first mutant, and a mutant covered by a test file the initial test run did not time, use the
    * global timeout: a new process loads every class its first tests touch.
    */
  case object PerMutant extends TimeoutScope
}
