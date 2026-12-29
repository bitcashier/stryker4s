package stryker4s.run

import cats.effect.IO
import fs2.io.file.Files
import mutationtesting.{Location, Position}
import stryker4s.testkit.Stryker4sIOSuite

import scala.concurrent.duration.*

class MutantTimingsTest extends Stryker4sIOSuite {

  private val key = MutantKey("src/main/scala/A.scala", "EqualityOperator", "a\t!=\nb", Location(Position(3, 4), Position(3, 9)))

  test("a row names the mutant, its place, its status, its time, its covering tests' time and their count") {
    val row = MutantTiming.row(MutantTiming(key, "12", "Killed", 1500.millis, Some(2.seconds), 3))
    assertEquals(row, "12\tsrc/main/scala/A.scala\t3\t4\tEqualityOperator\ta != b\tKilled\t1500\t2000\t3")
  }

  test("a row leaves the expected time empty when a covering test had none") {
    val row = MutantTiming.row(MutantTiming(key, "2", "Survived", 7.millis, None, 1))
    assertEquals(row.split("\t", -1).toSeq.drop(7), Seq("7", "", "1"))
  }

  test("the file holds the header and every recorded timing, by mutant id") {
    Files[IO].tempDirectory.use { dir =>
      val file = dir / "report" / "mutant-timings.tsv"
      for {
        timings <- MutantTimings.empty
        _ <- timings.record(MutantTiming(key, "10", "Killed", 1.second, None, 1))
        _ <- timings.record(MutantTiming(key, "9", "Timeout", 2.seconds, Some(1.second), 2))
        _ <- timings.writeTo(file)
        lines <- Files[IO].readUtf8Lines(file).filter(_.nonEmpty).compile.toList
      } yield assertEquals(lines.map(_.split("\t").head), List("id", "9", "10"))
    }
  }
}
