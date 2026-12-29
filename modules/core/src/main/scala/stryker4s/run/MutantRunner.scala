package stryker4s.run

import cats.data.{EitherT, NonEmptyList}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import fansi.Color
import fs2.io.file.{Files, Path}
import fs2.{Pipe, Stream}
import io.circe.Json
import mutationtesting.{
  MutantResult,
  MutantStatus,
  MutationTestResult,
  TestDefinition,
  TestFile,
  TestFileDefinitionDictionary
}
import stryker4s.config.Config
import stryker4s.exception.{InitialTestRunFailedException, UnableToFixCompilerErrorsException}
import stryker4s.extension.DurationExtensions.*
import stryker4s.extension.FileExtensions.*
import stryker4s.files.FileResolver
import stryker4s.log.Logger
import stryker4s.model.*
import stryker4s.report.{MutantTestedEvent, Reporter}
import stryker4s.testrunner.api.FailedTestDefinition

import java.nio
import scala.collection.immutable.SortedMap

class MutantRunner(
    createTestRunnerPool: Path => Either[NonEmptyList[CompilerErrMsg], Resource[IO, TestRunnerPool]],
    fileResolver: FileResolver,
    rollbackHandler: RollbackHandler,
    reporter: Reporter
)(implicit config: Config, log: Logger) {

  def apply(mutatedFiles: Vector[MutatedFile]): IO[RunResult] =
    CoveringTestOrder.readPreviousReport(config.mutantRun.previousReport).flatMap { previousReport =>
      runRollingBack(mutatedFiles, previousReport)
        // Failed at removing the non-compiling mutants
        .leftMap(UnableToFixCompilerErrorsException(_))
        .rethrowT
    }

  /** Runs the mutants. On compile errors, the mutants that caused them are removed and it runs again, as often as it
    * takes: a compiler reports some errors only once the earlier ones are gone (a macro expands only after the code
    * around it type checks). Every round removes at least one mutant or gives up, so it ends.
    */
  private def runRollingBack(
      mutatedFiles: Vector[MutatedFile],
      previousReport: Option[MutationTestResult[Json]]
  ): EitherT[IO, NonEmptyList[CompilerErrMsg], RunResult] =
    EitherT(run(mutatedFiles, previousReport))
      // Handle compile errors and run again
      .leftFlatMap { errors =>
        log.info(s"Attempting to remove ${errors.size} mutant(s) that gave a compile error...")
        EitherT
          .fromEither[IO](rollbackHandler.rollbackFiles(errors, mutatedFiles))
          .ensure(errors)(_.compileErrors.values.exists(_.nonEmpty))
          .flatMap { case RollbackResult(newFiles, rollbackedMutants) =>
            // Combine the results of the run with the results of the rollbacked mutants
            runRollingBack(newFiles.toVector, previousReport)
              .map(r => r.copy(results = r.results.alignCombine(rollbackedMutants)))
          }
      }

  def run(
      mutatedFiles: Seq[MutatedFile],
      previousReport: Option[MutationTestResult[Json]] = none
  ): IO[Either[NonEmptyList[CompilerErrMsg], RunResult]] = {
    prepareEnv(mutatedFiles).use { path =>
      createTestRunnerPool(path).traverse {
        _.use { testRunnerPool =>
          for {
            initialTestRunResult <- testRunnerPool.loan.use(testrunner => initialTestRun(testrunner))
            testFiles = createTestFileDictionary(initialTestRunResult)
            testOrder <- CoveringTestOrder(previousReport)
            timings <- MutantTimings.empty
            t <- runMutants(mutatedFiles, testRunnerPool, initialTestRunResult, testOrder, timings).timed
            (duration, results) = t
            _ <- timings.writeTo(MutantRunner.timingsFile)
          } yield RunResult(results, testFiles, duration)
        }
      }
    }
  }

  private def createTestFileDictionary(initialTest: InitialTestRunResult): Option[TestFileDefinitionDictionary] = {
    if (initialTest.testNames.isEmpty) none
    else
      initialTest.testNames
        .map(testFile =>
          testFile.fullyQualifiedName.replace(".", "/") + ".scala" -> TestFile(
            testFile.definitions.map(s => TestDefinition(id = s.id.toString, s.name, none))
          )
        )
        .toMap
        .some
  }

  def prepareEnv(mutatedFiles: Seq[MutatedFile]): Resource[IO, Path] = {
    val targetDir = config.baseDir / "target"
    for {
      _ <- Files[IO].createDirectories(targetDir).toResource
      tmpDir <- prepareTmpDir(targetDir)
      _ <- setupFiles(tmpDir, mutatedFiles.toSeq).toResource
    } yield tmpDir
  }

  private def prepareTmpDir(targetDir: Path): Resource[IO, Path] = {
    val tmpDirCreated = if (config.staticTmpDir) {
      val staticTmpDir = targetDir / "stryker4s-tmpDir"
      Files[IO].createDirectory(staticTmpDir).as(staticTmpDir)
    } else {
      Files[IO].createTempDirectory(targetDir.some, "stryker4s-", none)
    }
    Resource.makeCase(tmpDirCreated)(tmpDirFinalizeCase)
  }

  private def tmpDirFinalizeCase: (Path, Resource.ExitCase) => IO[Unit] = {
    case (tmpDir, Resource.ExitCase.Succeeded | Resource.ExitCase.Canceled) =>
      if (config.cleanTmpDir) {
        Files[IO].deleteRecursively(tmpDir)
      } else {
        IO(log.info(s"Not deleting $tmpDir (turn off cleanTmpDir to disable this). Please clean it up manually."))
      }
    case (tmpDir, _: Resource.ExitCase.Errored) =>
      // Enable the user do some manual actions before she retries.
      IO(log.warn(s"Not deleting $tmpDir after error. Please clean it up manually."))
  }

  private def setupFiles(tmpDir: Path, mutatedFiles: Seq[MutatedFile]): IO[Unit] =
    IO(log.info(s"Setting up environment for ${mutatedFiles.size} mutated file(s)...")) *>
      IO(log.debug("Using temp directory: " + tmpDir)) *> {
        val mutatedPaths = mutatedFiles.map(_.fileOrigin)
        val unmutatedFilesStream =
          fileResolver.files
            .filterNot(mutatedPaths.contains)
            .through(writeOriginalFile(tmpDir))

        val mutatedFilesStream = Stream
          .emits(mutatedFiles)
          .through(writeMutatedFile(tmpDir))
        (unmutatedFilesStream merge mutatedFilesStream).compile.drain
      }

  def writeOriginalFile(tmpDir: Path): Pipe[IO, Path, Unit] =
    in =>
      in.parEvalMapUnordered(Config.cpuParallelism) { file =>
        val newSubPath = file.inSubDir(tmpDir)

        IO(log.debug(s"Copying $file to $newSubPath")) *>
          Files[IO].createDirectories(newSubPath.parent.get) *>
          Files[IO].copy(file, newSubPath).void
      }

  def writeMutatedFile(tmpDir: Path): Pipe[IO, MutatedFile, Unit] =
    _.parEvalMapUnordered(Config.cpuParallelism) { mutatedFile =>
      val targetPath = mutatedFile.fileOrigin.inSubDir(tmpDir)
      IO(log.debug(s"Writing ${mutatedFile.fileOrigin} file to $targetPath")) *>
        Files[IO].createDirectories(targetPath.parent.get) >>
        mutatedFile
          .mutatedSourceText[IO]
          .through(Files[IO].writeUtf8(targetPath))
          .compile
          .drain
    }

  private def runMutants(
      mutatedFiles: Seq[MutatedFile],
      testRunnerPool: TestRunnerPool,
      coverageExclusions: InitialTestRunResult,
      testOrder: CoveringTestOrder,
      timings: MutantTimings
  ): IO[MutantResultsPerFile] = {
    val allMutants = mutatedFiles.flatMap(m => m.mutants.toVector.map(m.fileOrigin -> _))

    val (staticMutants, rest) = allMutants.partition(m => coverageExclusions.staticMutants.contains(m._2.id))

    val (noCoverageMutants, testableMutants) =
      rest.partition(m => coverageExclusions.hasCoverage && !coverageExclusions.coveredMutants.contains(m._2.id))

    if (noCoverageMutants.nonEmpty) {
      log.info(
        s"${noCoverageMutants.size} mutant(s) detected as having no code coverage. They will be skipped and marked as ${Color
            .Magenta("NoCoverage")}"
      )
      log.debug(s"NoCoverage mutant ids are: ${noCoverageMutants.map(_._2.id).mkString(", ")}")
      if (testableMutants.isEmpty && staticMutants.isEmpty) {
        log.warn(
          "All mutants have no code coverage and will not be tested. This typically means that the test runner did not collect any coverage information."
        )
        log.warn(
          "You can enable 'log-test-runner-stdout' in your configuration to see test runner output and diagnose the issue. See https://stryker-mutator.io/docs/stryker4s/configuration/ for more information."
        )
      }
    }

    if (staticMutants.nonEmpty) {
      log.info(
        s"${staticMutants.size} mutant(s) detected as static. They will be skipped and marked as ${Color.Magenta("Ignored")}"
      )
      log.debug(s"Static mutant ids are: ${staticMutants.map(_._2.id).mkString(", ")}")
    }

    def mapPureMutants[K, V, VV](l: Seq[(K, V)], f: V => VV) =
      Stream.emits(l).map { case (k, v) => k -> f(v) }

    // Map all static mutants
    val static = mapPureMutants(staticMutants, staticMutant)
    // Map all no-coverage mutants
    val noCoverage = mapPureMutants(noCoverageMutants, noCoverageMutant(_))

    // Run all testable mutants
    val totalTestableMutants = testableMutants.size
    val scheduled = MutantSchedule.ordered[(Path, MutantWithId)](
      testableMutants,
      _._2.id,
      coverageExclusions.coveredMutants,
      config.mutantRun.mutantOrder
    )
    val testedMutants = Stream
      .emits(scheduled)
      .through(testRunnerPool.run { case (testRunner, (path, mutant)) =>
        val coverageForMutant = coverageExclusions.coveredMutants.getOrElse(mutant.id, Seq.empty)
        val metadata = mutant.mutatedCode.metadata
        val key = MutantKey(
          path.relativePath.toString.replace('\\', '/'),
          metadata.mutatorName,
          metadata.replacement,
          metadata.location
        )
        IO(log.debug(s"Running mutant ${mutant.id.value} (${metadata.mutatorName} at ${metadata.location.show})")) *>
          testOrder.order(key, coverageForMutant).flatMap { orderedCoverage =>
            testRunner.runMutant(mutant, orderedCoverage).timed.flatMap { case (duration, result) =>
              IO(log.debug(s"Mutant ${mutant.id} tested in ${duration.toHumanReadable}")) *>
                timings.record(
                  MutantTiming.of(key, result, duration, MutantSchedule.expected(orderedCoverage), orderedCoverage.size)
                ) *>
                testOrder.recordKill(result, orderedCoverage).as(path -> result)
            }
          }
      })
      .observe(in => in.as(MutantTestedEvent(totalTestableMutants)).through(reporter.mutantTested))

    // Back to per-file structure
    implicit val pathOrdering: Ordering[Path] = implicitly[Ordering[nio.file.Path]].on[Path](_.toNioPath)
    implicit val mutantResultOrdering: Ordering[MutantResult] = Ordering.String.on[MutantResult](_.id)

    (static ++ noCoverage ++ testedMutants)
      .foldMap { case (a, b) => SortedMap(a -> Vector(b)) }
      .map(_.map { case (k, v) => k -> v.sorted })
      .compile
      .lastOrError
  }

  def initialTestRun(testRunner: TestRunner): IO[InitialTestRunResult] = {
    IO(log.info("Starting initial test run...")) *>
      testRunner.initialTestRun().flatMap { result =>
        if (!result.isSuccessful)
          IO.raiseError(
            InitialTestRunFailedException(
              "Initial test run failed. Please make sure your tests pass before running Stryker4s." +
                failedTestsText(result.failedTests)
            )
          )
        else
          IO(log.info("Initial test run succeeded! Testing mutants...")).as(result)
      }
  }

  /** The failed tests of an initial test run, each with its failure: the first line after the test's name, the next
    * ones indented below it, up to [[MaxFailureLines]] lines a test, then a count of the lines left out. A failure
    * often says what went wrong only past its first line (a test runner's "... said:" before a child JVM's output).
    */
  private def failedTestsText(failedTests: Seq[FailedTestDefinition]): String =
    if (failedTests.isEmpty) ""
    else
      failedTests
        .map(test => s"\n  ${test.fullyQualifiedName} ${test.name}${test.message.fold("")(failureText)}")
        .mkString(s"\n${failedTests.size} test(s) failed:", "", "")

  private def failureText(message: String): String = {
    val lines = message.linesIterator.toVector
    val shown = lines.take(MutantRunner.MaxFailureLines)
    val left = lines.size - shown.size
    val first = shown.headOption.fold("")(line => s": $line")
    val rest = shown.drop(1).map(line => s"\n      $line").mkString
    val omitted = if (left > 0) s"\n      ... $left more line(s)" else ""
    first + rest + omitted
  }

  private def staticMutant(mutant: MutantWithId): MutantResult = mutant
    .toMutantResult(
      MutantStatus.Ignored,
      statusReason =
        "This is a 'static' mutant and can not be tested. If you still want to have this mutant tested, change your code to make this value initialize each time it is called.".some
    )
    .copy(static = true.some)

  private def noCoverageMutant(mutant: MutantWithId): MutantResult = mutant
    .toMutantResult(
      MutantStatus.NoCoverage,
      statusReason = "This mutant was not covered by any code.".some
    )

}

object MutantRunner {

  /** Where each tested mutant's time is written ([[MutantTimings]]), beside the reports */
  def timingsFile(implicit config: Config): Path = config.baseDir / "target/stryker4s-report/mutant-timings.tsv"

  /** The most lines of one failed test's failure the initial test run's error shows */
  val MaxFailureLines = 40
}
