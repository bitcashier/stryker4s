package stryker4s.run

import stryker4s.config.MutantOrder
import stryker4s.model.MutantId
import stryker4s.testrunner.api.TestFile

import scala.concurrent.duration.{FiniteDuration, NANOSECONDS}

/** The order the testable mutants are handed to the test-runners (`mutant-order`). */
object MutantSchedule {

  /** `mutants` in the configured order. `longest-first`: by the summed initial-run time of each mutant's covering
    * tests, longest first; a mutant one of whose covering tests has no time goes after those with one; ties keep their
    * order.
    */
  def ordered[A](
      mutants: Seq[A],
      idOf: A => MutantId,
      coverage: Map[MutantId, Seq[TestFile]],
      order: MutantOrder
  ): Seq[A] =
    order match {
      case MutantOrder.Source       => mutants
      case MutantOrder.LongestFirst =>
        mutants.sortBy { mutant =>
          expectedNanos(coverage.getOrElse(idOf(mutant), Seq.empty)).fold((1, 0L))(nanos => (0, -nanos))
        }
    }

  /** The summed time of the covering tests; none when one of them has no time */
  def expectedNanos(tests: Seq[TestFile]): Option[Long] =
    if (tests.nonEmpty && tests.forall(_.duration.isDefined)) Some(tests.flatMap(_.duration).map(_.toNanos).sum)
    else None

  /** [[expectedNanos]] as a duration */
  def expected(tests: Seq[TestFile]): Option[FiniteDuration] = expectedNanos(tests).map(FiniteDuration(_, NANOSECONDS))
}
