package stryker4s.model

import cats.data.NonEmptyList
import fs2.io.file.Path
import mutationtesting.Location
import stryker4s.config.MutateRange

/** A file to mutate, and which of its mutants to keep */
final case class FileToMutate(path: Path, scope: MutationScope)

object FileToMutate {
  def wholeFile(path: Path): FileToMutate = FileToMutate(path, MutationScope.WholeFile)
}

/** Which of a file's mutants a run keeps, from the `mutate` setting */
sealed trait MutationScope extends Product with Serializable {
  def includes(location: Location): Boolean
}

object MutationScope {

  /** No range names the file: every mutant in it */
  case object WholeFile extends MutationScope {
    override def includes(location: Location): Boolean = true
  }

  /** The mutants that overlap at least one of the ranges given for the file */
  final case class InRanges(ranges: NonEmptyList[MutateRange]) extends MutationScope {
    override def includes(location: Location): Boolean = ranges.exists(_.overlaps(location))
  }
}
