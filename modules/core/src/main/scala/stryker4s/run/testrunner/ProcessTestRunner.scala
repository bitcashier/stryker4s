package stryker4s.run.testrunner

import cats.data.NonEmptyList
import cats.effect.{Deferred, IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.*
import fs2.Stream
import fs2.io.file.{Files, Path}
import fs2.io.process.{Process, ProcessBuilder}
import mutationtesting.{MutantResult, MutantStatus}
import stryker4s.config.Config
import stryker4s.extension.DurationExtensions.*
import stryker4s.log.Logger
import stryker4s.model.*
import stryker4s.run.TestRunner
import stryker4s.run.process.ProcessResource
import stryker4s.testrunner.api.*

import java.io.File
import java.net.{ConnectException, SocketException, StandardProtocolFamily}
import scala.concurrent.duration.*

/** A TestRunner that runs tests in a forked JVM (the `stryker4s-testrunner` process), communicating over a socket.
  */
class ProcessTestRunner(
    testProcess: TestRunnerConnection,
    coverageAnalysis: CoverageAnalysis = CoverageAnalysis.PER_TEST_FILE
) extends TestRunner {

  override def runMutant(mutant: MutantWithId, testsToRun: Seq[TestFile]): IO[MutantResult] = {
    val request =
      StartTestRun.of(mutant.id, testsToRun.map(_.fullyQualifiedName), PerTestCoverage.selectedTests(testsToRun))
    val coveredBy = testsToRun.flatMap(_.definitions).map(_.id).some

    testProcess.sendMessage(request).map {
      case TestsSuccessful(testsCompleted) =>
        mutant.toMutantResult(MutantStatus.Survived, testsCompleted = testsCompleted.some, coveredBy = coveredBy)
      case TestsUnsuccessful(testsCompleted, failedTests) =>
        mutant.toMutantResult(
          MutantStatus.Killed,
          testsCompleted = testsCompleted.some,
          coveredBy = coveredBy,
          killedBy = extractKilledBy(testsToRun, failedTests).some,
          statusReason = extractStatusReason(failedTests)
        )
      case ErrorDuringTestRun(message) =>
        mutant.toMutantResult(MutantStatus.Killed, statusReason = message.some, coveredBy = coveredBy)
      case _ => mutant.toMutantResult(MutantStatus.RuntimeError, coveredBy = coveredBy)
    }
  }

  /** Map failed test names to their corresponding test ids.
    */
  private def extractKilledBy(
      testsToRun: Seq[TestFile],
      failedTests: Seq[FailedTestDefinition]
  ): Seq[TestDefinitionId] =
    failedTests.flatMap { failedTest =>
      testsToRun
        .find(t => failedTest.fullyQualifiedName.contains(t.fullyQualifiedName))
        .flatMap(_.definitions.find(_.name == failedTest.name).map(_.id))
    }

  /** Extract the status reason from the failed tests into a single string (or None).
    */
  private def extractStatusReason(failedTests: Seq[FailedTestDefinition]): Option[String] =
    NonEmptyList
      .fromList(
        failedTests
          .flatMap(test => test.message.map(msg => fansi.Str(test.name, ": ", msg).render))
          .toList
      )
      .map(_.mkString_("\n\n"))

  /** The initial test run runs the tests twice, to collect coverage and to find the 'static' mutants among the covered
    * ones. A mutant is static if it is initialized only once, so mutation switching can not change it: a `val a = 2`
    * inside an `object`, for example. The first run collects the coverage and times each test file. The second runs
    * again in the same process, where a static mutant's code is not run again: a mutant the first run covered and the
    * second did not is static.
    *
    * The second run runs only the test files that covered a mutant in the first, and is left out when none did: a test
    * file that covered no mutant runs the same code again, so it covers none in the second run either and can not tell
    * a mutant from a static one. That assumes a test file does not depend on which test files ran before it, the
    * assumption a mutant's test run already makes, as it runs only the test files that cover the mutant.
    *
    * @see
    *   https://github.com/stryker-mutator/stryker4s/pull/565#issuecomment-688438699
    */
  override def initialTestRun(): IO[InitialTestRunResult] =
    initialTestRunOf(Seq.empty, coverageAnalysis).flatMap { firstRun =>
      val testFiles = firstRun.coverageTestNameMap.testFiles.values.toSeq
      val perTest = coverageAnalysis == CoverageAnalysis.PER_TEST
      val firstCoverage =
        if (perTest) PerTestCoverage.byMutant(CoverageReport(firstRun.coverageTestNameMap), orderedTestFiles(firstRun))
        else CoverageReport(firstRun.coverageTestNameMap)
      val coveringTestFiles = ProcessTestRunner.coveringTestFileNames(firstRun.coverageTestNameMap)
      val secondRun =
        if (coveringTestFiles.isEmpty) IO.pure(none[CoverageTestRunResult])
        else initialTestRunOf(coveringTestFiles, CoverageAnalysis.PER_TEST_FILE).map(_.some)

      secondRun.map { secondRun =>
        InitialTestRunCoverageReport(
          firstRun.isSuccessful && secondRun.forall(_.isSuccessful),
          firstCoverage,
          secondRun.fold(CoverageReport.empty)(run => CoverageReport(run.coverageTestNameMap)),
          firstRun.duration,
          if (perTest) PerTestCoverage.merged(orderedTestFiles(firstRun)) else testFiles,
          (firstRun.failedTests ++ secondRun.toList.flatMap(_.failedTests)).distinct
        )
      }
    }

  /** The test files of a run in the order the test-runner made their entries */
  private def orderedTestFiles(run: CoverageTestRunResult): Seq[TestFile] =
    run.coverageTestNameMap.testFiles.toSeq.sortBy(_._1.value).map(_._2)

  private def initialTestRunOf(testFileNames: Seq[String], analysis: CoverageAnalysis): IO[CoverageTestRunResult] =
    testProcess.sendMessage(StartInitialTestRun(testFileNames, analysis)).flatMap {
      case result: CoverageTestRunResult => IO.pure(result)
      case other                         => IO.raiseError(new MatchError(other))
    }
}

object ProcessTestRunner {
  private val classPathSeparator = java.io.File.pathSeparator

  /** The names of the test files that covered at least one mutant, in the order they were first reported */
  def coveringTestFileNames(coverage: CoverageTestNameMap): Seq[String] =
    coverage.testsByMutant.values
      .flatMap(_.testFileIds)
      .toSeq
      .distinct
      .sortBy(_.value)
      .flatMap(coverage.testFiles.get)
      .map(_.fullyQualifiedName)
      .distinct

  /** Create a [[ProcessTestRunner]], wrapped with timeout, max-reuse and retry handling.
    */
  def create(
      javaHome: Option[File],
      classpath: Seq[Path],
      javaOpts: Seq[String],
      envVars: Map[String, String],
      testGroups: Seq[TestGroup],
      id: TestRunnerId,
      timeout: Deferred[IO, FiniteDuration]
  )(implicit
      config: Config,
      log: Logger
  ): Resource[IO, TestRunner] = {
    // Timeout will be set by timeoutRunner after initialTestRun
    val innerTestRunner = newProcess(javaHome, classpath, javaOpts, envVars, testGroups, id)

    val withTimeout = TestRunner.timeoutRunner(timeout, innerTestRunner)

    val maybeWithMaxReuse = config.maxTestRunnerReuse.filter(_ > 0) match {
      case Some(reuses) => TestRunner.maxReuseTestRunner(reuses, withTimeout)
      case None         => withTimeout
    }

    val withRetryReuseAndTimeout = TestRunner.retryRunner(maybeWithMaxReuse)

    withRetryReuseAndTimeout
  }

  def newProcess(
      javaHome: Option[File],
      classpath: Seq[Path],
      javaOpts: Seq[String],
      envVars: Map[String, String],
      testGroups: Seq[TestGroup],
      id: TestRunnerId
  )(implicit config: Config, log: Logger): Resource[IO, ProcessTestRunner] =
    for {
      socketAddress <- getSocketAddress(id).toResource
      _ <- createProcess(javaHome, classpath, javaOpts, envVars, socketAddress, id)
      conn <- connectToProcess(socketAddress)
      _ <- setupTestRunner(conn, testGroups).toResource
    } yield new ProcessTestRunner(conn, coverageAnalysisOf(config))

  /** The test-runner's name of the configured `coverage-analysis` */
  def coverageAnalysisOf(config: Config): CoverageAnalysis = config.mutantRun.coverageAnalysis match {
    case stryker4s.config.CoverageAnalysis.PerTestFile => CoverageAnalysis.PER_TEST_FILE
    case stryker4s.config.CoverageAnalysis.PerTest     => CoverageAnalysis.PER_TEST
  }

  def createProcess(
      javaHome: Option[File],
      classpath: Seq[Path],
      javaOpts: Seq[String],
      envVars: Map[String, String],
      socketAddress: GenSocketAddress,
      id: TestRunnerId
  )(implicit
      log: Logger,
      config: Config
  ): Resource[IO, Process[IO]] = {
    val classpathString = classpath.map(_.toString).mkString(classPathSeparator)
    val javaBin = javaHome.fold("java")(h => (Path.fromNioPath(h.toPath()) / "bin" / "java").toString)
    val allArgs = List(
      "-Xmx4G",
      "-cp",
      classpathString
    ) ++ javaOpts ++ args(socketAddress)

    val logger = config.debug.logTestRunnerStdout
      .guard[Option]
      .as((m: String) => IO(log.debug(s"[test-runner $id] $m")))

    for {
      args <-
        if (!sys.props.get("java.version").exists(_.startsWith("1.8.")))
          // Create a file with all arguments to pass to the java process
          // Sometimes the classpath and arguments is too long for the OS to handle, so we write it to a file and pass the file as argument
          Files[IO].tempFile
            .flatMap(argfile =>
              Stream
                .emits(allArgs)
                .intersperse(" ")
                .through(Files[IO].writeUtf8(argfile))
                .compile
                .resource
                .drain
                .as(List(s"@$argfile"))
            )
        // Argfiles are not supported in Java 8
        else Resource.pure[IO, List[String]](allArgs)
      _ <- IO(log.debug(s"Starting process '$javaBin ${args.mkString(" ")}'")).toResource
      process <- ProcessResource.fromProcessBuilder(testRunnerProcess(javaBin, args, envVars), logger)
      _ <- IO(log.debug(s"Started test-runner process for id $id")).toResource
    } yield process
  }

  /** The test-runner process, started in the project's base directory with the project's test environment variables
    * added to the inherited environment.
    */
  def testRunnerProcess(javaBin: String, args: List[String], envVars: Map[String, String])(implicit
      config: Config
  ): ProcessBuilder =
    ProcessBuilder(javaBin, args).withWorkingDirectory(config.baseDir).withExtraEnv(envVars)

  private def args(address: GenSocketAddress)(implicit config: Config): Seq[String] = {
    // The main class of the `stryker4s-testrunner` artifact, which must be on the classpath
    val mainClass = "stryker4s.testrunner.TestRunnerMain"
    val sysProps = address match {
      case SocketAddress(_, port)  => s"-D${TestProcessProperties.port}=$port"
      case UnixSocketAddress(path) => s"-D${TestProcessProperties.unixSocketPath}=$path"
      case other: GenSocketAddress => throw new IllegalArgumentException(s"Unknown socket address type: $other")
    }
    val debugArgs =
      if (config.debug.debugTestRunner)
        Seq("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:8000")
      else Seq.empty

    // Debug arguments must go before the main class
    debugArgs ++ Seq(sysProps, mainClass)
  }

  private def connectToProcess(
      socketAddress: GenSocketAddress
  )(implicit log: Logger): Resource[IO, TestRunnerConnection] = {
    val name = socketAddress match {
      case UnixSocketAddress(path) => path
      case SocketAddress(_, port)  => s"port :$port"
      case other: GenSocketAddress => throw new IllegalArgumentException(s"Unknown socket address type: $other")
    }

    SocketTestRunnerConnection
      .create(socketAddress)
      .retryWithBackoff(
        6,
        0.2.seconds,
        delay => IO(log.debug(s"Could not connect to test process. Retrying after ${delay.toHumanReadable}..."))
      )
      .evalTap(_ => IO(log.debug(s"Connected to test process at $name")))
      .onFinalize(IO(log.debug(s"Closing test-runner at $name")))
  }

  def setupTestRunner(
      testProcess: TestRunnerConnection,
      testGroups: Seq[TestGroup]
  ): IO[Unit] = {
    val testContext = TestProcessContext(testGroups)

    testProcess
      .sendMessage(testContext)
      .ensureOr(r =>
        new RuntimeException(s"Expected a SetupTestContextSuccessful, but got ${r.getClass().getSimpleName()}")
      ) {
        case SetupTestContextSuccessful() => true
        case _                            => false
      }
      .void
  }

  def getSocketAddress(id: TestRunnerId): IO[GenSocketAddress] =
    unixSocketSupported.ifM(
      // Creates a temp file and then deletes it. But this ensures there is a known unique path for the socket
      Files[IO]
        .tempFile(None, "s4s-", ".sock", None)
        .use(path => IO.pure(UnixSocketAddress(path.toString))),
      IO.pure {
        val portStart = 13336
        SocketAddress(ipv4"127.0.0.1", Port.fromInt(portStart + id.value).get)
      }
    )

  /** Check if unix domain sockets are supported on this platform. If not, we fall back to TCP sockets.
    *
    * @see
    *   https://github.com/typelevel/fs2/blob/fdaae8959ad5d64fa0d30d78d9821897e7148bcf/io/jvm/src/main/scala/fs2/io/net/JdkUnixSocketsProvider.scala#L39
    */
  def unixSocketSupported: IO[Boolean] = IO(StandardProtocolFamily.values.size > 2)

  implicit final class ResourceOps[A](val resource: Resource[IO, A]) extends AnyVal {

    /** Retry creating the resource, with an increasing (doubling) backoff until the resource is created, or fails
      * @param maxAttempts
      *   times.
      */
    final def retryWithBackoff(
        maxAttempts: Int,
        delay: FiniteDuration,
        onError: FiniteDuration => IO[Unit]
    ): Resource[IO, A] = {
      resource.handleErrorWith[A] {
        case _: ConnectException | _: SocketException if maxAttempts != 0 =>
          (onError(delay) *> IO.sleep(delay)).toResource *>
            retryWithBackoff(maxAttempts - 1, delay * 2, onError)
        case e => Resource.raiseError[IO, A, Throwable](new RuntimeException("Could not connect to testprocess", e))
      }
    }
  }

}
