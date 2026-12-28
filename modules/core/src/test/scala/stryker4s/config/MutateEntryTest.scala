package stryker4s.config

import cats.effect.IO
import ciris.ConfigValue
import mutationtesting.{Location, Position}
import stryker4s.config.source.DefaultsConfigSource
import stryker4s.testkit.{LogMatchers, Stryker4sIOSuite}

class MutateEntryTest extends Stryker4sIOSuite with LogMatchers {

  test("an entry with no range is a glob") {
    assertEquals(MutateEntry.parse("**/main/scala/**.scala"), Right(MutateEntry.Glob("**/main/scala/**.scala")))
    assertEquals(MutateEntry.parse("!**/Foo.scala"), Right(MutateEntry.Glob("!**/Foo.scala")))
    assertEquals(MutateEntry.parse("C:/project/src/Foo.scala"), Right(MutateEntry.Glob("C:/project/src/Foo.scala")))
  }

  test("a line range covers its lines from the start of the first to the end of the last") {
    assertEquals(
      MutateEntry.parse("src/a.scala:10-20"),
      Right(MutateEntry.FileRange("src/a.scala", MutateRange(10, 0, 20, MutateRange.EndOfLine)))
    )
  }

  test("a range with columns, either of them optional, as Stryker JS writes it") {
    assertEquals(
      MutateEntry.parse("src/b.scala:5:3-5:12"),
      Right(MutateEntry.FileRange("src/b.scala", MutateRange(5, 3, 5, 12)))
    )
    assertEquals(
      MutateEntry.parse("src/b.scala:5-6:4"),
      Right(MutateEntry.FileRange("src/b.scala", MutateRange(5, 0, 6, 4)))
    )
    assertEquals(
      MutateEntry.parse("C:/project/src/b.scala:5:3-6"),
      Right(MutateEntry.FileRange("C:/project/src/b.scala", MutateRange(5, 3, 6, MutateRange.EndOfLine)))
    )
  }

  test("an entry is written back as it was given") {
    List("src/a.scala:10-20", "src/b.scala:5:3-5:12", "src/b.scala:5-6:4", "src/c.scala:7:2-9", "**/x/**.scala")
      .foreach(entry => assertEquals(MutateEntry.parse(entry).map(_.text), Right(entry)))
  }

  test("an invalid range is refused, naming the entry and why") {
    val refused = Map(
      "src/a.scala:10" -> "'10' is not a range",
      "src/a.scala:10-" -> "'10-' is not a range",
      "src/a.scala:1-2-3" -> "'1-2-3' is not a range",
      "src/a.scala:0-5" -> "lines count from 1",
      "src/a.scala:20-10" -> "the range ends at line 10, before it starts (line 20)",
      "src/a.scala:5:12-5:3" -> "the range ends at column 3, before it starts (column 12)",
      "src/a.scala:99999999999-1" -> "'99999999999' is too large a number",
      "src/**/a.scala:1-2" -> "a range can only be given on one file, not on a glob",
      "!src/a.scala:1-2" -> "a range can not be given on an excluded (`!`) pattern"
    )
    refused.foreach { case (entry, why) =>
      val error = MutateEntry.parse(entry).leftValue
      assert(error.startsWith(s"invalid mutate entry '$entry': "), error)
      assert(error.contains(why), error)
    }
  }

  test("an invalid range fails loading the config, naming the entry") {
    val result = new ConfigLoader[IO](new DefaultsConfigSource[IO]() {
      override def mutate = ConfigValue.default(Seq("src/a.scala:1-5", "src/b.scala:9-3")).covary[IO]
    }).config.attempt

    result
      .map(_.leftValue.messages.toList.mkString)
      .asserting(message => assert(message.contains("invalid mutate entry 'src/b.scala:9-3'"), message))
  }

  test("a range overlaps a mutant that shares a position with it, columns counting from 0") {
    def at(startLine: Int, startColumn: Int, endLine: Int, endColumn: Int) =
      Location(Position(startLine, startColumn), Position(endLine, endColumn))
    val range = MutateRange(5, 10, 7, 20)

    assert(range.overlaps(at(6, 1, 6, 5)), "inside")
    assert(
      range.overlaps(at(4, 1, 5, 12)),
      "reaching in from before (its last character, before report column 12, is column 10)"
    )
    assert(!range.overlaps(at(4, 1, 5, 11)), "ending just before its first column (its last character is column 9)")
    assert(range.overlaps(at(7, 21, 8, 3)), "starting at its last column")
    assert(range.overlaps(at(1, 1, 9, 1)), "around it")
    assert(!range.overlaps(at(4, 1, 5, 10)), "ending before its first column")
    assert(!range.overlaps(at(7, 22, 7, 30)), "starting after its last column")
    assert(!range.overlaps(at(8, 1, 8, 5)), "on a later line")
    assert(!range.overlaps(at(3, 1, 4, 99)), "on an earlier line")
  }
}
