package stryker4s.run

import cats.effect.{IO, Ref}
import fs2.Stream
import fs2.io.file.{Files, Path}
import mutationtesting.MutantResult

import scala.concurrent.duration.FiniteDuration

/** How long a tested mutant's test run took, against what its covering tests took in the initial test run: what a
  * per-mutant timeout (`timeout-scope` per-mutant) has to be measured from.
  *
  * @param expected
  *   the summed initial-run time of the covering tests the mutant ran, none when one of them has no time
  */
final case class MutantTiming(
    key: MutantKey,
    mutantId: String,
    status: String,
    elapsed: FiniteDuration,
    expected: Option[FiniteDuration],
    coveringTests: Int
)

object MutantTiming {

  def of(key: MutantKey, result: MutantResult, elapsed: FiniteDuration, expected: Option[FiniteDuration], tests: Int) =
    MutantTiming(key, result.id, result.status.toString, elapsed, expected, tests)

  val Header: String =
    "id\tfile\tline\tcolumn\tmutator\treplacement\tstatus\telapsed_ms\texpected_ms\tcovering_tests"

  /** One tab-separated row; the replacement's tabs and line breaks as spaces */
  def row(timing: MutantTiming): String = {
    val start = timing.key.location.start
    val replacement = timing.key.replacement.map(c => if (c == '\t' || c == '\n' || c == '\r') ' ' else c)
    Seq(
      timing.mutantId,
      timing.key.file,
      start.line.toString,
      start.column.toString,
      timing.key.mutatorName,
      replacement,
      timing.status,
      timing.elapsed.toMillis.toString,
      timing.expected.fold("")(_.toMillis.toString),
      timing.coveringTests.toString
    ).mkString("\t")
  }
}

/** The timings of one run's tested mutants, in the order they finished */
final class MutantTimings private (timings: Ref[IO, Vector[MutantTiming]]) {

  def record(timing: MutantTiming): IO[Unit] = timings.update(_ :+ timing)

  def all: IO[Vector[MutantTiming]] = timings.get

  /** Writes them to `file` (`mutant-timings.tsv` beside the reports), a header and a row each, sorted by mutant id */
  def writeTo(file: Path): IO[Unit] =
    all.flatMap { rows =>
      val sorted = rows.sortBy(timing => scala.util.Try(timing.mutantId.toInt).getOrElse(Int.MaxValue))
      val lines = Stream.emit(MutantTiming.Header) ++ Stream.emits(sorted.map(MutantTiming.row))
      file.parent.fold(IO.unit)(dir => Files[IO].createDirectories(dir)) *>
        lines.intersperse("\n").append(Stream.emit("\n")).through(Files[IO].writeUtf8(file)).compile.drain
    }
}

object MutantTimings {
  def empty: IO[MutantTimings] = Ref[IO].of(Vector.empty[MutantTiming]).map(new MutantTimings(_))
}
