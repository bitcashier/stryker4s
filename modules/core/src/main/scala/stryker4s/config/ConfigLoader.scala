package stryker4s.config

import cats.effect.Async
import cats.syntax.all.*
import ciris.*
import fs2.io.file.Files
import stryker4s.config.codec.CirisConfigDecoders
import stryker4s.config.source.ConfigSource
import stryker4s.log.Logger
import stryker4s.run.process.Command

/** Combines a ConfigSource into a Config object
  */
private class ConfigLoader[F[_]](source: ConfigSource[F]) extends CirisConfigDecoders {

  def thresholds: ConfigValue[F, Thresholds] = (
    source.thresholdsHigh,
    source.thresholdsLow,
    source.thresholdsBreak
  ).parMapN(Thresholds.apply).as(using validateThresholds)

  def dashboard: ConfigValue[F, DashboardOptions] = (
    source.dashboardBaseUrl,
    source.dashboardReportType,
    source.dashboardProject,
    source.dashboardVersion,
    source.dashboardModule
  ).parMapN(DashboardOptions.apply)

  def debug: ConfigValue[F, DebugOptions] = (
    source.debugLogTestRunnerStdout,
    source.debugDebugTestRunner
  ).parMapN(DebugOptions.apply)

  def mutantRun: ConfigValue[F, MutantRunOptions] = (
    source.timeoutScope,
    source.previousReport,
    source.coverageAnalysis,
    source.mutantOrder
  ).parMapN(MutantRunOptions.apply)

  def mutation: ConfigValue[F, MutationOptions] = (
    source.macroCalls,
    source.mutationLevel
  ).parMapN(MutationOptions.apply)

  def testRunner: ConfigValue[F, Command] = (
    source.testRunnerCommand,
    source.testRunnerArgs
  ).parMapN(Command.apply)

  def config: ConfigValue[F, Config] = (
    source.mutate.as[Seq[MutateEntry]],
    source.testFilter,
    source.baseDir,
    source.reporters,
    source.files,
    source.excludedMutations,
    mutation,
    thresholds,
    dashboard,
    source.timeout,
    source.timeoutFactor,
    mutantRun,
    source.maxTestRunnerReuse,
    source.legacyTestRunner,
    source.scalaDialect,
    source.concurrency,
    debug,
    source.staticTmpDir,
    source.cleanTmpDir,
    testRunner,
    source.openReport,
    source.showHelpMessage
  ).parMapN(Config.apply)

}

object ConfigLoader {

  def load[F[_]: Async](source: ConfigSource[F])(implicit log: Logger) =
    Async[F].delay(
      log.info(
        "Loading config. Read how to configure Stryker4s here: https://stryker-mutator.io/docs/stryker4s/configuration/"
      )
    ) *>
      new ConfigLoader(source).config.load[F]

  def loadAll[F[_]: Async: Files](extraConfigSources: List[ConfigSource[F]])(implicit log: Logger): F[Config] = for {
    aggregated <- ConfigSource.aggregate[F](extraConfigSources)
    config <- load[F](aggregated)
  } yield config

}
