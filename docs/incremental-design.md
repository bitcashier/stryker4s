# Incremental mutation runs: a design (bitcashier fork, not built)

Status: design only, written for 1.1.2-bitcashier.8 (2026-12-28). Nothing here is implemented. This page says what an
incremental run would reuse, the key that makes a reuse safe, and how a periodic full run checks it.

## What it would do

A run given an earlier report (`previous-report`, which 1.1.2-bitcashier.8 already reads to order tests) copies a
mutant's earlier result instead of running its tests, when nothing the result depends on has changed. Every other mutant
runs as today. Upstream Stryker JS has a mode like this (`--incremental`); it keys a reuse on the mutant's source and
the test files' source, which misses a change to code the mutated code calls.

## The key

A result can be reused only if every input that decides it is the same. For one mutant those are:

1. The mutant: its file's path, its mutator, its replacement, its location, and the text of the file it is in (a hash).
   The location alone is not enough: an edit above it moves nothing a key on line and column would see, if the line
   count stays the same, and changes the code around it.
2. The test files that cover it: their names, from the coverage of this run's initial test run. A different set of
   covering test files is a different result.
3. **The main classes on each covering test file's runtime path**: a hash of the bytes of every compiled main class the
   test file loaded while it ran in the initial test run, recorded per test file.

The third part is the strict one and the reason this is not built yet. The tempting shortcut, a hash of the module's
compiled main classes, is wrong in both directions:

- Too wide: any change in the module invalidates every mutant, so a run reuses nothing after an ordinary commit.
- Too narrow: a test file also runs main classes of other modules (a shared `common` module, a library the module
  depends on, generated code). A change there can turn a Killed mutant into a Survivor (the killing test now takes another
  path) or the reverse, and a key on the module's own classes would reuse the stale result.

What a test file actually ran is what decides its result, so the key records that, per test file:

- In the coverage pass, the test-runner records which classes each test file loads. The forked test-runner sees every
  class its class loader defines; recording the class names per active test file (the `setActiveTest` boundaries that
  time each test file in 1.1.2-bitcashier.8) gives the set. A class first loaded by an earlier test file is still on a
  later one's path, so the set must be "classes used", not "classes loaded first here": record a class against every
  test file that runs code in it, for example with the same per-test-file coverage switch the mutants use, on a class
  initialisation probe; how to see a class used by a later test file without instrumenting every class is the open
  question to settle first (a JFR class-loading event shows only the first load).
- Hash each recorded class's bytes (from the classpath the test-runner was started with), and combine them into one hash
  per test file.
- Write the per-test-file hashes into the report (a fork-only field next to `testFiles`), so the next run can compare.

A mutant's result is reused only if parts 1 and 2 match exactly and part 3 matches for every covering test file.
Test classes are part of part 3's path too: a changed test file changes its own hash.

## What still runs

- Every mutant whose key changed, and every mutant the earlier report does not have.
- Survivors whose key matched may be reused; Killed ones may also be checked cheaply instead: run only the test file
  that killed them before (the ordering 1.1.2-bitcashier.8 does), which is an exact check, not a reuse.
- Static, NoCoverage and CompileError mutants are decided before any test runs and need no reuse.

## The cross-check

Until the key is proven, a reuse is an assumption. So:

- A scheduled full run (weekly, say) runs every mutant with no reuse, then compares each mutant's status with what an
  incremental run on the same commit would have reused. Any mutant whose reused status differs from the full run's is a
  failure of the key: the cross-check reports it (mutant, both statuses, which key part matched) and fails.
- The full run's report becomes the base the next incremental runs reuse from, so a stale result lives at most until
  the next full run.
- Only after the cross-check has stayed clean over several weeks of ordinary commits should a gate trust incremental
  results on their own.

## Per-test coverage, and what it can share with the key

Built in 1.1.2-bitcashier.11 as `coverage-analysis: perTest` (docs/configuration.md), opt-in:

- Recording: ScalaTest's `TestStarting` reaches a custom reporter (`-C`) only through its `DispatchReporter`, which hands
  events to another thread, so it can not switch coverage in the test's own thread. What ScalaTest's sbt runner does
  call synchronously, in the test's thread, is the test interface's `EventHandler`, once a test ENDS (`SbtReporter`).
  So a test's end closes the coverage entry that was active (`coverage.closeActiveTest`): it holds what ran since the
  test before it ended, and becomes that one test's (`TestFile.single_test`); a fresh entry of the file takes over. A
  suite's constructor and `beforeAll` fall to its first test, which a selected run of it repeats; what runs after the
  last test (`afterAll`) stays in an entry standing for the whole file. Only `org.scalatest.tools.Framework`'s groups
  record this way; munit and the others keep per-file coverage.
- Running: a mutant covered only by single tests of a file sends that file's test names in `StartTestRun.selected_tests`;
  the test-runner replaces the file's selectors with a `TestSelector` each. A file any whole-file entry covers runs whole.
  Files still go in `CoveringTestOrder`'s order; tests within a file keep their discovery order.
- Constraint: as designed, a selected run must not change what the full run decides: the comparison is a run with
  `perTest` against one without on the same commit, and a status they disagree on is a finding against it.
- Sharing with the key: the same recording point. A file's class set would be the union of its tests' sets.

## Not in this design

- Mutating only the files or lines changed since the base: that is the caller's choice of `mutate` entries (globs, and
  since 1.1.2-bitcashier.10 a file's changed line ranges, `path:10-20`), and a mutant outside them still needs the key
  above, because what it calls may have changed.
