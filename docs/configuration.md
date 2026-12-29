---
title: Configuration
custom_edit_url: https://github.com/stryker-mutator/stryker4s/edit/master/docs/configuration.md
sidebar_position: 2
---

Stryker4s can be configured in multiple ways. You can use a configuration file, set it in your build tool settings, or pass it as command-line arguments. This page describes all configuration options and how to set them.

Configuration methods can be combined seamlessly. The priority is as follows:

1. Command-line arguments
2. Configuration file
3. Build tool settings

| Source         | [CLI args](#cli-args) | [Build tool settings](#build-tool-settings-sbt) | [Config file](#config-file) |
| -------------- | --------------------- | ----------------------------------------------- | --------------------------- |
| Sbt plugin     | ✅                    | ✅                                              | ✅                          |
| Mill plugin    | ✅                    | ✅                                              | ✅                          |
| Maven plugin   | ❌                    | ❌                                              | ✅                          |
| Command runner | ✅                    | N/A                                             | ✅                          |

<small>Build tool and CLI configuration is available since Stryker4s v0.17.0. If you are looking to configure previous versions, see [here](https://github.com/stryker-mutator/stryker4s/blob/v0.16.1/docs/configuration.md).</small>

### CLI args

All configuration options can be set from the command line. The command line arguments are the same as the config keys, but in kebab-case. For example, `base-dir` becomes `--base-dir`. The command line arguments are case-insensitive.

```sh
sbt stryker --base-dir submodule1 --mutate "**/main/scala/**/*.scala"
```

:::tip
Some options also have short versions. You can use the `--help` flag to see all available options, their short and long forms, and their descriptions.
:::

### Build tool settings (sbt)

Some default values will be read by the sbt project configuration, but you can override sbt setting keys. Each key is named `stryker` followed by the camelCase name of the config key:

```scala
strykerBaseDir := "submodule1"
strykerMutate := Seq("src/main/scala/**/*.scala")
core / strykerDashboardModule := "core"
```

You can also see the value of a key by running e.g. `sbt show strykerBaseDir`.

:::tip
In `*.sbt` files the keys are imported automatically, in `project/*.scala` files you can import them from `import stryker4s.sbt.Stryker4sPlugin.autoImport._`. Your editor will autocomplete the keys for you.
:::

### Build tool settings (Mill)

The Mill plugin reads some default values from the module, but you can override them by defining `stryker`-prefixed members on the module the `Stryker4sModule` trait is mixed into. Each member is named `stryker` followed by the camelCase name of the config key and returns a `T[Option[_]]`:

```scala
import stryker4s.mill.Stryker4sModule

object core extends ScalaModule, Stryker4sModule {
  override def strykerMutate = Some(Seq("src/main/scala/**/*.scala"))
  override def strykerConcurrency = Some(4)
  override def strykerDashboardModule = Some("core")
}
```

### Config file

The `stryker4s.conf` file is read from the root of the project. This file is read in the HOCON-format. All configuration should be in the "stryker4s" namespace and in kebab-case.

```conf
stryker4s {
  base-dir = "submodule1"
  mutate = [ "**/main/scala/**/*.scala" ]
  # Your configuration here
}
```

## General config

### `mutate` (`Seq[String]`)

**Config file:** `mutate: [ "**/main/scala/**/*.scala" ]`  
**Sbt:** `strykerMutate := Seq("**/main/scala/**/*.scala")`  
**Mill:** `override def strykerMutate = Some(Seq("**/main/scala/**/*.scala"))`  
**CLI:** `--mutate "**/main/scala/**/*.scala"`  
**Default value:** `[ "**/main/scala/**/*.scala" ]`

With `mutate` you configure the subset of files to use for mutation testing.
Generally speaking, these should be your own source files.  
The default for this will find files in the common Scala project format.

You can _ignore_ files by adding an exclamation mark (`!`) at the start of an expression.

An entry can also name one file with a range of it, as StrykerJS writes it: `src/main/scala/Foo.scala:10-20` mutates
lines 10 to 20 of `Foo.scala`, and `src/main/scala/Foo.scala:5:3-6:12` mutates from line 5, column 3 to line 6, column 12
(either column may be left out). Lines count from 1 and columns from 0, both ends included; a start column left out is
the start of the line, an end column left out is the end of the line. A mutant is kept when its code shares at least one
position with a range given for its file, so a mutant that reaches into the range from outside it (an `if` around a
changed condition) is kept. To mutate only what a change touched, give each changed file the ranges of its changed
lines, for example `mutate: [ "src/main/scala/Foo.scala:10-20", "src/main/scala/Foo.scala:42-42", "src/main/scala/Bar.scala:5-9" ]`.

- A range selects its file even when no glob does. A file with a range keeps only the mutants in its ranges, even when a
  glob also selects it; the files a glob selects that have no range keep every mutant, as before ranges existed.
- A `!` glob still leaves a file out, a range given for it included.
- A range is given on one file's path (relative to `base-dir`, or absolute), not on a glob, and not on a `!` entry.
- An entry ending in `:` and digits, `:` and `-` that is not a valid range (`Foo.scala:10`, `Foo.scala:0-5`,
  `Foo.scala:20-10`) is a configuration error naming the entry.
- The filter applies to every kind of mutant alike: those in fields and initialisers (static mutants included) and those
  reported as ignored, which a range leaves out of the report when they are outside it.

### `test-filter` (`Seq[String]`)

**Config file:** `test-filter: [ "com.mypackage.MyTest" ]`  
**Sbt:** `strykerTestFilter := Seq("com.mypackage.MyTest")`  
**Mill:** `override def strykerTestFilter = Some(Seq("com.mypackage.MyTest"))`  
**CLI:** `--test-filter com.mypackage.MyTest`  
**Default value:** `[]`  
**Since:** `v0.8.0`

With `test-filter` you configure the subset of tests to use for mutation testing. By default, all tests are included.
You can use a wildcard pattern: `com.mypackage.*`.

[`Tests.Filter`](https://www.scala-sbt.org/1.x/docs/Testing.html#Filter+classes) is used. You can _ignore_ tests by adding an exclamation mark (`!`) at the start of an expression.

Note: Not supported in the command-runner plugin.

### `files` (`Seq[String]`)

**Config file:** `files: [ "**/main/scala/**/*.scala" ]`  
**Sbt:** `strykerFiles := Seq("**/main/scala/**/*.scala")`  
**Mill:** `override def strykerFiles = Some(Seq("**/main/scala/**/*.scala"))`  
**CLI:** `--files "**/main/scala/**/*.scala"`  
**Default value:** `[ "**", "!target/**", "!project/**", "!.metals/**", "!.bloop/**", "!.idea/**" ]`

With `files` you can choose which files should be included in your mutation run sandbox.
This is normally not needed as it defaults to all files not ignored by git. If you do need to override `files` (for example, when your project isn't in a git repository), you can override the `files` config.

You can _ignore_ files by adding an exclamation mark (`!`) at the start of an expression.

### `base-dir` (`String`)

**Config file:** `base-dir: '/usr/your/project/folder/here'`  
**Sbt:** `strykerBaseDir := file("./submodule1")`  
**Mill:** N/A (derived from the module's `moduleDir`)  
**CLI:** `--base-dir submodule1`  
**Default value:** The current working directory

With `base-dir` you specify the directory from which stryker4s starts and searches for mutations. The default for this is the directory from which the project is being run, which should be fine in most cases. This value can also be relative to the current working directory, E.G.: `base-dir: submodule1` to set the base-dir to a submodule of your project.

### `reporters` (`Seq[String]`)

**Config file:** `reporters: ["console", "html", "json", "dashboard"]`  
**Sbt:** `strykerReporters := Seq("console", "html", "json", "dashboard")`  
**Mill:** `override def strykerReporters = Some(Seq("console", "html", "json", "dashboard"))`  
**CLI:** `--reporters html --reporters console`  
**Default value:** The `console` and `html` reporters

With `reporters` you can specify reporters for stryker4s to use. The following reporters are supported:

- `console` will output progress and the final result to the console.
- `html` outputs a nice HTML report to `target/stryker4s-report-$timestamp/index.html`. See the [mutation-testing-elements repo](https://github.com/stryker-mutator/mutation-testing-elements/tree/master/packages/elements#readme) for more information.
- `json` writes a json of the mutation result to the same folder as the HTML reporter. The JSON is in the [mutation-testing-report-schema](https://github.com/stryker-mutator/mutation-testing-elements/tree/master/packages/report-schema#readme) format.
- `dashboard` reporter sends a report to https://dashboard.stryker-mutator.io, enabling you to add a fancy mutation score badge to your readme, as well as hosting your HTML report on the dashboard! It uses the [dashboard.\*](#dashboard-object) configuration options. See the [dashboard docs](../General/dashboard.md) for more info. The dashboard reporter only works on JDK 11 or higher.

### `open-report` (`Boolean`)

**Config file:** `open-report: true` 
**Sbt:** `strykerOpenReport := true`  
**Mill:** `override def strykerOpenReport = Some(true)`  
**CLI:** `--open-report`  
**Default value:** `false`  

Open the HTML report in the default browser after the mutation run is finished.

### `mutation-level` (`String`)

**Config file:** `mutation-level: method`  
**Sbt:** `strykerMutationLevel := "method"`  
**CLI:** `--mutation-level method`  
**Default value:** `operator`  
**Since:** `v1.1.2-bitcashier.9` (the bitcashier fork)

What a mutant changes:

- `operator` (the default): one operator, literal or method call, by the mutators below. Its score is the mutation score.
- `method`: "extreme mutation", as PIT's [Descartes](https://github.com/STAMP-project/pitest-descartes) engine does
  it. Each method gets one mutant whose whole body is replaced by a default of the method's declared result type, and
  no operator is mutated. A surviving mutant is a pseudo-tested method: its tests pass whatever it returns or does.

| Declared result type | The body is replaced by |
| --- | --- |
| `Unit` | `()` |
| `Boolean` | `false`, and `true` (two mutants) |
| `Int`, `Long`, `Short`, `Byte`, `Double`, `Float` | `0` |
| `BigDecimal`, `BigInt` | `BigDecimal(0)`, `BigInt(0)` |
| `String` | `""` |
| `Option[A]` | `None` |
| `List[A]` | `Nil` |
| `Seq`, `IndexedSeq`, `Vector`, `Set`, `Map`, `Iterable` and the other collections in `MethodBodyDefault.Collections` | `<the type as written>.empty` |
| any other type that is also the type of a parameter | that parameter (an `A => A` identity) |

Stryker4s reads syntax only, with no type information, so a method that declares no result type is skipped, and so
is one whose type has no default that is safe to construct (an abstract type, an effect such as `IO[A]`, `Either`, a
type of the project's own). A skipped method is reported as an `Ignored` `MethodBody` mutant whose reason says why, so
the report counts them; so is a method whose body already is the default. A method whose default does not compile
in its place (a `BigDecimal` that is `java.math.BigDecimal`, a narrowing `0`) is rolled back as a compile error.

It is a cheap first pass, far fewer mutants than `operator`, never the verdict: the console's score line says
`Method-level score (extreme mutation, not the mutation score)` and the JSON report's `config` has
`"mutation-level": "method"`. The mutators are named `MethodBody`, so `excluded-mutations` and
`@SuppressWarnings(Array("stryker4s.mutation.MethodBody"))` work on them as on the others.

### `excluded-mutations` (`Seq[String]`)

**Config file:** `excluded-mutations: ["BooleanLiteral"]`  
**Sbt:** `strykerExcludedMutations := Seq("BooleanLiteral")`  
**Mill:** `override def strykerExcludedMutations = Some(Seq("BooleanLiteral"))`  
**CLI:** `--excluded-mutations BooleanLiteral`  
**Default value:** `[]`

With `excluded-mutations`, you can turn off certain mutations in the project. Allowed values are the following:

- `EqualityOperator`
- `BooleanLiteral`
- `ConditionalExpression`
- `LogicalOperator`
- `StringLiteral`
- `MethodExpression`
- `RegularExpression`
- `MethodBody` (only made at [`mutation-level`](#mutation-level-string) `method`)

### `macro-calls` (`Seq[String]`)

**Config file:** `macro-calls: ["quote", "run", "query", "querySchema"]`  
**Sbt:** `strykerMacroCalls := Seq("quote", "run", "query", "querySchema")`  
**Mill:** `override def strykerMacroCalls = Some(Seq("quote", "run", "query", "querySchema"))`  
**CLI:** `--macro-calls quote --macro-calls run`  
**Default value:** `["quote", "run", "query", "querySchema"]`

The names of methods whose arguments a macro reads as code, such as [Quill](https://zio.dev/zio-quill/)'s `quote` and `run`, which translate a query into SQL at compile time. A mutation switch in such an argument is code the macro can not translate, so no mutants are placed in the arguments of these calls: their mutations are reported as ignored. A call is matched by its method name alone (`quote(...)`, `ctx.run(...)`, `querySchema[Person](...)`, `ctx run q`), whatever it is called on. Set it to `[]` to mutate inside every call.

### `thresholds` (`object`)

**Config file:** `thresholds{ high=80, low=60, break=0 }`  
**Sbt:** `strykerThresholdsHigh := 80; strykerThresholdsLow := 60; strykerThresholdsBreak := 0`  
**Mill:** `override def strykerThresholdsHigh = Some(80)` (and `strykerThresholdsLow` / `strykerThresholdsBreak`)  
**CLI:** `--thresholds.high 80 --thresholds.low 60 --thresholds.break 0`  
**Default values:** `high=80`, `low=60`, `break=0`

Specify the thresholds for mutation scores.

- `mutation score >= high`: Success! Mutation score will be logged at the INFO level.
- `high > mutation score >= low`: Warning! Mutation score will be logged at the WARN level.
- `mutation score < low`: Dangerously low! Mutation score will be logged at the ERROR level with an extra warning.
- `mutation score < break`: Error! Stryker will exit with exit code 1, indicating a build failure.

Setting `break=0` (default value) ensures that the build will never fail.

### `dashboard.*` (`object`)

**Config file:** `dashboard { module="core" }`  
**Sbt:** `strykerDashboardProject := "myproject"; strykerDashboardModule := "core"`  
**Mill:** `override def strykerDashboardProject = Some("myproject")` (and `strykerDashboardModule` / `strykerDashboardBaseUrl` / `strykerDashboardReportType` / `strykerDashboardVersion`)  
**CLI:** `--dashboard.project "myproject" --dashboard.module core`  
**Default values:** `dashboard { base-url="https://dashboard.stryker-mutator.io", project="github.com/$USER/$PROJECT_NAME", report-type=full, version=$BRANCH }` if filled by CI environment

Settings for the dashboard [reporter](#reporters-seqstring). See the [dashboard docs](../General/dashboard.md). Note that the values should be kebab-case, not camelCase. If nothing is configured, Stryker4s will try to retrieve the values from one of the supported CI environments:

- Travis
- CircleCI
- GitHub actions

### `scala-dialect` (`String`)

**Config file:** `scala-dialect: "2.13"`  
**Sbt:** `strykerScalaDialect := scala.meta.dialects.Scala3`  
**Mill:** `override def strykerScalaDialect = Some(scala.meta.dialects.Scala3)`  
**CLI:** `--scala-dialect "scala3"`  
**Default value:** the project's Scala version, derived from the build (falling back to `scala213source3`)  
**Since:** `v0.10.1`

Set the Scala dialect that should be used for parsing Scala files. The sbt, Mill and Maven plugins derive this from the project's Scala version (and `-Xsource:3` flag) automatically, so you normally don't need to set it. When it can't be derived (for example in the command runner), it falls back to Scala 2.13 with `-Xsource:3`, as this has the widest compatibility. If you are running into issues with parsing Scala syntax, you can override this value.

Valid values are Scala-versions without a patch version (`scala2.12`, `212`, `2.12`, `2`, `3`, `3.2`). If you use `-Xsource:3` you can use `scala212source3` or `scala213source3`. The full list can be found [here](https://github.com/stryker-mutator/stryker4s/blob/master/modules/core/src/main/scala/stryker4s/config/codec/CirisConfigDecoders.scala#L109-L124).

### `static-tmp-dir` (`Boolean`)

**Config file:** `static-tmp-dir: true`  
**Sbt:** `strykerStaticTmpDir := true`  
**Mill:** `override def strykerStaticTmpDir = Some(true)`  
**CLI:** `--static-tmp-dir`  
**Default value:** `false`  
**Since:** `v0.15.0`

This will force the temporary dir to be created at a static path (`target/stryker4s-tmpDir`).

Recommended when using stryker4s with Bazel (Bazel uses the path to the workspace to determine where to store the
local cache - hashes the path to create the sandbox's name) as it speeds up mutation testing greatly.

### `clean-tmp-dir` (`Boolean`)

**Config file:** `clean-tmp-dir: false`  
**Sbt:** `strykerCleanTmpDir := false`  
**Mill:** `override def strykerCleanTmpDir = Some(false)`  
**CLI:** `--clean-tmp-dir=false`  
**Default value:** `true`  
**Since:** `v0.15.0`

Temporary dir will be autodeleted at exit if this option is set. Turning it off is useful for debugging purposes.
If cleaning the temporary dir is disabled, you need to clean the temporary dir manually before restarting stryker4s.

On error the temporary dir is never deleted (even if this option is set).

## Test runner config

These options configure the forked test runner that the sbt, Mill and Maven plugins all use. The sbt and Mill plugins additionally expose them as build-tool settings (shown below); for the Maven plugin, set them in `stryker4s.conf`. The exception is [`legacy-test-runner`](#legacy-test-runner-boolean), which only applies to the sbt plugin.

### `timeout-factor` (`Double`)

**Config file:** `timeout-factor: 1.5`  
**Sbt:** `strykerTimeoutFactor := 1.5`  
**Mill:** `override def strykerTimeoutFactor = Some(1.5)`  
**CLI:** `--timeout-factor 1.5`  
**Default value:** `1.5`  
**Since:** `v0.10.0`

See [timeout](#timeout-finiteduration)

### `timeout` (`FiniteDuration`)

**Config file:** `timeout: 5000`  
**Sbt:** `strykerTimeout := 5.seconds`  
**Mill:** `override def strykerTimeout = Some(5.seconds)` (with `import scala.concurrent.duration.*`)  
**CLI:** `--timeout 5s`  
**Default value:** `5 seconds`  
**Since:** `v0.10.0`

When Stryker4s is mutating code, it cannot determine indefinitely whether a code mutation results in an infinite loop (see [Halting problem](https://en.wikipedia.org/wiki/Halting_problem)).
In order to battle infinite loops, a test run gets killed after a certain period of time. This period is configurable with two settings: `timeout` and `timeoutFactor`.
To calculate the actual timeout in milliseconds the following formula is used:

```
timeoutForTestRun = netTime * timeoutFactor + timeout
```

`netTime` is calculated during the initial test run. The result is logged on `info` level. For example: `Timeout set to 5600ms (net 400 milliseconds)`. With [timeout-scope](#timeout-scope-string) `per-mutant`, that global timeout is the most a mutant gets: its own `netTime` is the time its covering test files took in the initial test run.

With `timeout-factor` you can configure the allowed deviation relative to the time of a normal test run. Tweak this if you notice that mutants are prone to creating slower code, but not infinite loops.
`timeout` lets you configure an absolute deviation. Use it if you run Stryker on a busy machine and you need to wait longer to make sure that the code indeed entered an infinite loop. It can be configured using a number of milliseconds (`5000`) or a duration string (`5s`, `5000ms`)

### `timeout-scope` (`String`)

**Config file:** `timeout-scope: per-mutant`  
**Sbt:** `strykerTimeoutScope := "per-mutant"`  
**CLI:** `--timeout-scope per-mutant`  
**Default value:** `global`  
**Since:** `v1.1.2-bitcashier.8` (the bitcashier fork)

What a mutant's `netTime` (see [timeout](#timeout-finiteduration)) is:

- `per-mutant`: the time the mutant's covering test files took in the initial test run, so a mutant covered by a few fast test files times out after seconds, not after the whole test suite's time. It is never more than the global timeout below. A test-runner process's first mutant gets the global timeout (the process loads the classes its first tests touch), and so does a mutant covered by a test file the initial test run did not time (a test runner of an older version).
- `global` (the default): the whole initial test run's time, the same for every mutant (the behaviour before this setting).

A mutant that is slower than its own timeout but would have finished within the global one is reported as `Timeout`, not `Killed` or `Survived`. That happens: on a bitcashier/core shard (treasury, 2026-12-28) 5 of 183 killed mutants, whose killing tests wait on concurrent work, became Timeouts after about 5 seconds instead of being killed within 23, so `per-mutant` is not the default.

### `coverage-analysis` (`String`)

**Config file:** `coverage-analysis: perTest`  
**Sbt:** `strykerCoverageAnalysis := "perTest"`  
**CLI:** `--coverage-analysis perTest`  
**Default value:** `perTestFile`  
**Since:** `v1.1.2-bitcashier.11` (the bitcashier fork)

Which tests a mutant's run runs:

- `perTestFile` (the default, the behaviour before this setting): every test of each test file whose tests ran the mutant's code in the initial test run.
- `perTest`: only the tests that ran it, through `TestSelector`s. The initial test run records coverage per test for ScalaTest's test files, and runs each of their tests ALONE (since `v1.1.2-bitcashier.12`): its own task, so its own instance of the suite, its constructor and `beforeAll` included. A test that reads what an earlier test of its file left in the suite (a memo, a lazily built fixture) runs that code itself and is credited with it, which is what it relies on when a mutant's run selects it without the tests before it (in `.11` the tests ran in one instance, and a test reading a memo an earlier test had filled was not credited: a mutant it killed ran without it and survived). What a file runs after a test (`afterAll`) is covered by the whole file. A test file whose tests do not all pass alone (one relies on another having run), whose tests can not be listed (nested suites, no no-argument constructor), or of a framework without per-test reports (munit among them) is run and covered whole. A test's time is its wall time, its suite's construction included. A mutant's `coveredBy` names only the tests that covered it.

The initial test run takes longer (each test's suite is built again). A test may still depend on state outside its suite (an `object`'s cache, a test left running), so a selected test can pass or fail where the whole file would not. Compare a run with `perTest` against one without, on the same commit, before relying on it: a mutant whose status differs is a finding against it.

### `mutant-timings.tsv`

**Since:** `v1.1.2-bitcashier.12` (the bitcashier fork)

Every run writes `target/stryker4s-report/mutant-timings.tsv`: a row per tested mutant (id, file, line, column, mutator, replacement, status, `elapsed_ms` its test run's wall time, `expected_ms` the summed initial-run time of the covering tests it ran, empty when one had none, `covering_tests`). It is what a [per-mutant timeout](#timeout-scope-string)'s factor and constant are measured from: a timeout must stay above every Killed and Survived mutant's `elapsed_ms`.

### `mutant-order` (`String`)

**Config file:** `mutant-order: longest-first`  
**Sbt:** `strykerMutantOrder := "longest-first"`  
**CLI:** `--mutant-order longest-first`  
**Default value:** `source`  
**Since:** `v1.1.2-bitcashier.11` (the bitcashier fork)

The order the mutants are handed to the test-runners: `source` (the default), as they were found, file by file; `longest-first`, by the initial test run's time of each mutant's covering tests, the longest first (a mutant with a covering test that has no time goes last), so the run does not end on one long mutant while the other runners are idle. It changes which runner tests a mutant and when, not what its run decides.

### `previous-report` (`Path`)

**Config file:** `previous-report: "target/previous/report.json"`  
**Sbt:** `strykerPreviousReport := file("target/previous/report.json")`  
**CLI:** `--previous-report target/previous/report.json`  
**Default value:** none  
**Since:** `v1.1.2-bitcashier.8` (the bitcashier fork)

A JSON report (the `json` reporter's `report.json`) of an earlier run. A mutant it says was killed runs the test files that killed it first, before its other covering test files. A file that is not there is skipped with a message (a first run has none); one that does not parse fails the run.

The covering test files of every mutant run in this order: the previous report's killers, then the test files that killed the most mutants so far in this run, then the fastest first by their time in the initial test run. A mutant's test run stops at the first test file that fails, so this order decides which test file kills it first, and `killedBy` in the report names the tests of that test file. It does not change whether a mutant is killed, as long as test files do not depend on each other.

### `max-test-runner-reuse` (`Int`)

**Config file:** `max-test-runner-reuse: 5`  
**Sbt:** `strykerMaxTestRunnerReuse := 3`  
**Mill:** `override def strykerMaxTestRunnerReuse = Some(3)`  
**CLI:** `--max-test-runner-reuse 3`  
**Default value:** disabled  
**Since:** `v0.10.0`

Restart the testrunner child process after every `n` mutation runs. Not recommended unless you are experiencing memory leaks that you are unable to resolve.

### `legacy-test-runner` (`Boolean`)

**Config file:** `legacy-test-runner: true`  
**Sbt:** `strykerLegacyTestRunner := true`  
**CLI:** `--legacy-test-runner`  
**Default value:** `false`  
**Since:** `v0.10.0`

> This option only applies to the **sbt** plugin. The Mill and Maven plugins do not support the legacy test runner.

Use the sbt testrunner that was the default before `v0.10.0`. This testrunner is a lot slower, so it is recommended to only enable this if you are running into issues with the new testrunner. You might want to take a look at [`max-test-runner-reuse`](#max-test-runner-reuse-int) first.

Cases where you might want to use this:

- Your code has lots of 'static' mutants (e.g. `val` in an `object`) which the new testrunner can not test.
- You are running into a bug with the new testrunner.
- Your testframework does not work with the testrunner.

For the last two cases, please [let us know by creating an issue](https://github.com/stryker-mutator/stryker4s/issues/new)!

### `concurrency` (`Int`)

**Config file:** `concurrency: 4`  
**Sbt:** `strykerConcurrency := 4`  
**Mill:** `override def strykerConcurrency = Some(4)`  
**CLI:** `--concurrency 4`  
**Default value:** `(cpuCoreCount / 4).rounded + 1`  
**Since:** `v0.12.0`

Set the concurrency of testrunners. Stryker4s will create this many testrunners to run mutants in parallel. This defaults to `(cpuCoreCount / 4).rounded + 1`. `cpuCoreCount` includes virtual processors such as from hyperthreading. This is a sane default for most use cases as most test frameworks already have some form of concurrency built in. But as always with concurrency, test it yourself to be sure of the best performance.

### `debug` (`object`)

Describes the `debug` config field

#### `debug-test-runner` (`Boolean`)

**Config file:** `debug { debug-test-runner: true }`  
**Sbt:** `strykerDebugDebugTestRunner := true`  
**Mill:** `override def strykerDebugDebugTestRunner = Some(true)`  
**CLI:** `--debug-test-runner`  
**Default value:** `false`  
**Since:** `v0.14.0`

Passes additional JVM options to the created testrunner which debuggers can use to attach and debug. Debugging is opened on port 8000. Also limits concurrency to 1. How to debug is specific to your IDE. The used JVM debug argument is:

```
-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:8000
```

To debug in VS Code, you can use (and edit) this `launch.json`:

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "scala",
      "name": "Attach to sbt test-runner",
      "request": "attach",
      "hostName": "127.0.0.1",
      "port": 8000,
      "buildTarget": "testRunner"
    }
  ]
}
```

#### `log-test-runner-stdout` (`Boolean`)

**Config file:** `debug { log-test-runner-stdout: true }`  
**Sbt:** `strykerDebugLogTestRunnerStdout := true`  
**Mill:** `override def strykerDebugLogTestRunnerStdout = Some(true)`  
**CLI:** `--log-test-runner-stdout`  
**Default value:** `false`  
**Since:** `v0.14.0`

By default, stdout from testrunners is not logged. With this option, stdout is sent to debug logging. Enabling this can be useful when debugging the testrunners, but is disabled by default because the output can be too much for normal debug logging.

## Process runner config

### `test-runner` (`object`)

**Config file:** `test-runner: { command: "sbt", args: "test" }`  
**Sbt:** N/A  
**CLI:** `--test-runner-command "sbt" --test-runner-args "test"`  
**Mandatory:** Yes

With `test-runner` you specify how stryker4s can invoke the test runner.  
Examples would be `sbt test`, `mvn test` or any other command to run your tests, including any parameters your tests might need.

**warning** The process runner should only be used when your specific test framework is not supported. Due to performance and predictability reasons.

## Other configuration options

### `log-level` (`String`)

**Default value:** `INFO`

How to adjust the loglevel depends on how you run stryker4s:

- sbt plugin
  - Add `stryker / logLevel := Level.Debug` to your build.sbt. Or use `set stryker / logLevel := Level.Debug` if you are in a sbt session.
  - Options: `Debug`, `Info`, `Warn`, `Error`
- Mill plugin
  - Pass Mill's `--debug` flag, like so: `./mill --debug foo.stryker`
- Commandrunner
  - Pass the loglevel as a parameter when running, like so: `--debug`
  - Options: `--debug`, `--info`, `--warn`, `--error` (not case sensitive)
- Maven plugin
  - As a command-line property, like so: `mvn -Dorg.slf4j.simpleLogger.defaultLogLevel=warn stryker4s:run`
    - Options: `trace`, `debug`, `info`, `warn`, or `error`
  - Debug logging with `-X` or `-debug`: `mvn -debug stryker4s:run`

**warning** This option cannot be set from stryker4s.conf.

## Excluding specific mutations

**Since:** `v0.9.0`

Using the `@SuppressWarnings` annotation, you can tell Stryker4s to ignore mutations in a code block. Annotate a code block with a `@SuppressWarnings` annotation, passing an array of mutation names you would like to ignore.

```scala
/** No booleans will be mutated
 */
@SuppressWarnings(Array("stryker4s.mutation.BooleanLiteral"))
RequestLogger(logHeaders = false, logBody = false)(ResponseLogger(logHeaders = false, logBody = true)(httpClient))
```

All mutation names are the same as for [Excluded mutations](#excluded-mutations-seqstring) and should be prefixed with `"stryker4s.mutation."`.
