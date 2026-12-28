package stryker4s.config

import cats.syntax.all.*
import mutationtesting.Location

/** One entry of the `mutate` setting: a glob of the files to mutate, or one file with the range of it to mutate.
  *
  * A range is written as Stryker JS writes it, a suffix on the file's path: `path:startLine-endLine` or
  * `path:startLine:startColumn-endLine:endColumn` (either column may be left out). Lines count from 1 and columns from
  * 0, as in Stryker JS; a start column left out is 0, an end column left out is the end of the line.
  */
sealed trait MutateEntry extends Product with Serializable {

  /** The pattern the file resolver matches files on: the glob, or the ranged file's path */
  def pattern: String

  /** The entry as it is written in the setting */
  def text: String
}

object MutateEntry {

  /** A glob (or with a leading `!`, a glob of files left out): every mutant in the files it selects */
  final case class Glob(pattern: String) extends MutateEntry {
    override def text: String = pattern
  }

  /** One file, with the range of it whose mutants are kept */
  final case class FileRange(file: String, range: MutateRange) extends MutateEntry {
    override def pattern: String = file
    override def text: String = s"$file:${range.text}"
  }

  /** An entry whose suffix after a `:` is only digits, `:` and `-` is meant as a range, and refused if it is not one */
  private val RangeSuffix = """(.+?):([0-9:-]+)""".r
  private val Range = """([0-9]+)(?::([0-9]+))?-([0-9]+)(?::([0-9]+))?""".r
  private val GlobCharacters = "*?[]{}"

  /** The entry, or why it is not a valid one (naming the entry) */
  def parse(entry: String): Either[String, MutateEntry] = entry match {
    case RangeSuffix(file, suffix) =>
      def invalid(why: String) = s"invalid mutate entry '$entry': $why".asLeft[MutateEntry]
      if (file.startsWith("!")) invalid("a range can not be given on an excluded (`!`) pattern")
      else if (file.exists(GlobCharacters.contains(_)))
        invalid(s"a range can only be given on one file, not on a glob ('$file')")
      else
        suffix match {
          case Range(startLine, startColumn, endLine, endColumn) =>
            MutateRange
              .from(startLine, Option(startColumn), endLine, Option(endColumn))
              .fold(invalid, range => FileRange(file, range).asRight)
          case _ =>
            invalid(s"'$suffix' is not a range: write startLine-endLine or startLine:startColumn-endLine:endColumn")
        }
    case glob => Glob(glob).asRight
  }
}

/** A range of a file, both ends included: lines count from 1 and columns from 0 (as Stryker JS counts them) */
final case class MutateRange(startLine: Int, startColumn: Int, endLine: Int, endColumn: Int) {

  /** Whether a mutant at `location` (a report location: lines and columns from 1, the end column just after the mutated
    * code) shares at least one position with this range. A mutant reaching into the range from outside it is kept, as
    * Stryker JS keeps it
    */
  def overlaps(location: Location): Boolean = {
    // In this range's coordinates, columns from 0: the mutant's first character, and its last (the report's end column
    // is the one after it)
    val (mutantStartLine, mutantStartColumn) = (location.start.line, location.start.column - 1)
    val (mutantEndLine, mutantEndColumn) = (location.end.line, location.end.column - 2)
    val startsBeforeRangeEnds =
      mutantStartLine < endLine || (mutantStartLine == endLine && mutantStartColumn <= endColumn)
    val endsAfterRangeStarts =
      mutantEndLine > startLine || (mutantEndLine == startLine && mutantEndColumn >= startColumn)
    startsBeforeRangeEnds && endsAfterRangeStarts
  }

  def text: String = {
    val start = if (startColumn == 0) s"$startLine" else s"$startLine:$startColumn"
    val end = if (endColumn == MutateRange.EndOfLine) s"$endLine" else s"$endLine:$endColumn"
    s"$start-$end"
  }
}

object MutateRange {

  /** The end column of a range that does not give one */
  val EndOfLine: Int = Int.MaxValue

  private[config] def from(
      startLine: String,
      startColumn: Option[String],
      endLine: String,
      endColumn: Option[String]
  ): Either[String, MutateRange] = {
    def number(digits: String) = Either.catchNonFatal(digits.toInt).leftMap(_ => s"'$digits' is too large a number")
    for {
      start <- number(startLine)
      startCol <- startColumn.traverse(number).map(_.getOrElse(0))
      end <- number(endLine)
      endCol <- endColumn.traverse(number).map(_.getOrElse(EndOfLine))
      _ <- Either.cond(start >= 1, (), s"lines count from 1, and the range starts at line $start")
      _ <- Either.cond(end >= start, (), s"the range ends at line $end, before it starts (line $start)")
      _ <- Either.cond(
        end > start || endCol >= startCol,
        (),
        s"the range ends at column $endCol, before it starts (column $startCol)"
      )
    } yield MutateRange(start, startCol, end, endCol)
  }
}
