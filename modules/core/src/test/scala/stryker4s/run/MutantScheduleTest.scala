package stryker4s.run

import stryker4s.config.MutantOrder
import stryker4s.model.MutantId
import stryker4s.testkit.Stryker4sSuite
import stryker4s.testrunner.api.TestFile

import scala.concurrent.duration.*

class MutantScheduleTest extends Stryker4sSuite {

  private val mutants = Seq(1, 2, 3, 4).map(MutantId(_))
  private val coverage = Map(
    MutantId(1) -> Seq(TestFile("A", Seq.empty, Some(1.second))),
    MutantId(2) -> Seq(TestFile("A", Seq.empty, Some(1.second)), TestFile("B", Seq.empty, Some(3.seconds))),
    MutantId(3) -> Seq(TestFile("C", Seq.empty, None)),
    MutantId(4) -> Seq(TestFile("D", Seq.empty, Some(2.seconds)))
  )

  test("longest-first hands out the longest expected mutant first, one without a time last") {
    assertEquals(
      MutantSchedule.ordered[MutantId](mutants, identity, coverage, MutantOrder.LongestFirst),
      Seq(2, 4, 1, 3).map(MutantId(_))
    )
  }

  test("source, the default, keeps the order the mutants were found in") {
    assertEquals(MutantSchedule.ordered[MutantId](mutants, identity, coverage, MutantOrder.Source), mutants)
  }
}
