package stryker4s.files

import cats.data.NonEmptyList
import cats.effect.IO
import fs2.Stream
import fs2.io.file.Path
import stryker4s.config.{Config, MutateEntry}
import stryker4s.model.{FileToMutate, MutationScope}

/** The files a run mutates, each with which of its mutants to keep */
trait MutateFileResolver {
  def files: Stream[IO, FileToMutate]
}

/** The files the `mutate` entries select: those its globs match, and every file a range is given for. A file with a
  * range keeps only the mutants that overlap one of its ranges, even when a glob selects it too; `!` globs still leave
  * files out
  */
class GlobMutateFileResolver protected[files] (basePath: Path, entries: Seq[MutateEntry]) extends MutateFileResolver {

  private val globs = new GlobFileResolver(basePath, entries.map(_.pattern))

  private val scopePerRangedFile: Map[Path, MutationScope] =
    entries
      .collect { case MutateEntry.FileRange(file, range) => absolute(basePath / file) -> range }
      .groupBy(_._1)
      .map { case (file, ranges) =>
        file -> MutationScope.InRanges(NonEmptyList.fromListUnsafe(ranges.map(_._2).toList))
      }

  override def files: Stream[IO, FileToMutate] =
    globs.files.map(path => FileToMutate(path, scopePerRangedFile.getOrElse(absolute(path), MutationScope.WholeFile)))

  private def absolute(path: Path): Path = path.absolute.normalize
}

object GlobMutateFileResolver {
  def apply()(implicit config: Config): GlobMutateFileResolver =
    new GlobMutateFileResolver(config.baseDir, config.mutate)
}
