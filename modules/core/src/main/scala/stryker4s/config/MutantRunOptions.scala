package stryker4s.config

import fs2.io.file.Path

/** How each mutant's test run is set up.
  *
  * @param timeoutScope
  *   what a mutant's timeout is measured from
  * @param previousReport
  *   a JSON report of an earlier run: each mutant it says was killed runs the test file that killed it first
  */
final case class MutantRunOptions(timeoutScope: TimeoutScope, previousReport: Option[Path])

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
