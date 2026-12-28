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

Wanted next as a runner speed-up (not built in 1.1.2-bitcashier.8): run only the tests inside a covering test file that
reached the mutant, not the whole file.

- Recording: coverage is switched per test file today (`setActiveTest` at each task). ScalaTest reports each test's
  start (`TestStarting`) to a `Reporter`; the test-runner would install one that switches the active test to the test,
  not the file, so `coverMutant` records (test file, test). munit and other frameworks need their own hook; a framework
  without one keeps per-file coverage.
- Running: a mutant's run would send `TaskDef`s with `TestSelector`s of the covering tests only (the sbt test interface
  already carries selectors, `TaskDefinition.selectors`), in the order `CoveringTestOrder` gives, tests ordered within
  a file by the same rules.
- Constraint: a test may depend on what earlier tests of its file set up (fixtures in the constructor, `beforeAll`,
  shared state), so a selector run can fail or pass where the whole file would not. Like the test-file order, it must
  not change what the full run decides: the periodic full run (whole covering files) stays the verdict, and a status
  that a per-test run and the full run disagree on is a finding against per-test selection, to be cross-checked the
  same way as reused results above.
- Sharing with the key: yes, the same recording point. Both need "what did this unit of tests touch", recorded at the
  switch of the active test: per-test coverage records mutants per test, the key records classes used per test file.
  One switch (per test where the framework reports tests, per file otherwise) can feed both, and a file's class set is
  the union of its tests' sets, so recording per test serves the key too.

## Not in this design

- Mutating only the files or lines changed since the base: that is the caller's choice of `mutate` entries (globs, and
  since 1.1.2-bitcashier.10 a file's changed line ranges, `path:10-20`), and a mutant outside them still needs the key
  above, because what it calls may have changed.
