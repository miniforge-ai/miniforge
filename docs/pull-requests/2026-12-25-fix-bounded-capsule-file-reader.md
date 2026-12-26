<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a governed implement reads its files from the capsule checkout, within limits

## Overview

A governed implement reads its files in scope from the capsule's checkout, and only from there. A file is read only
when it resolves to a regular file inside the checkout. At most 25 files are read (the shipped
`config/phase/file-context.edn`), and each is read in the capsule with `head -c`, so at most 16000 bytes and one
more reach the host. Each is kept to 16000 bytes and 500 lines, and
marked `:truncated?` when cut. The context pack's files, which come from the host worktree, are not used in a
governed run. An interrupt or an Error during a capsule read now propagates, also when the exec's exception carries
it as its cause, and so does an interrupt the exec returns as a result. Each capsule read's deadline comes from the
new `config/gate/timeouts.edn`.

Most of the code comes from the governed stack, #3275 and #3276, where it was already reviewed, without the parts
nothing on main would call. The byte cap and the interrupt fix are new.

## Motivation

On main, `implement-context/resolve-existing-files` takes the context pack's `:existing-files` first, and the pack
indexes the host worktree, which in a governed run is a placeholder at the base. Only without a pack did it read the
capsule, through `load-files-from-capsule`, which ran `cat <workdir>/<path>` for each path in scope:

1. No path check. A symlink in the checked-out tree, or a path with `..`, could put any file in the capsule into the
   prompt. The host's loader drops a path whose real path is outside the worktree.
2. No limits. The host's loader reads at most 25 files of 500 lines each. The capsule reader read every path in
   scope whole, so a wide scope or one large file could push the prompt past the model's input limit, and a large
   file named by the planner landed whole in host memory.
3. Its `(catch Exception _ nil)` turned a cancelled run's interrupt, wrapped as the cause of the exec's exception,
   into a missing file.

Copilot found the first two in its review of #3365. #3275 and #3276 already fix the path check and the pack, in
code that was reviewed there. This PR takes that code to main ahead of the stack and adds the byte cap. #3275's
reader caught a bare interrupt but not one carried as a cause, so this PR fixes that too.

## Changes in Detail

1. From #3275 (`feat/governed-phases-capsule-checkout`), in `gate/git_change.clj`:
   1. `completed-stdout` and `checkout-relative-path?`, unchanged. `capsule-read-timeout-ms`, which now reads its
      value from config (item 3.7).
   2. `checkout-file-cat`'s script, as `checkout-file-script`, which takes the read command as a parameter. With
      `cat` it gives `checkout-file-cat` character for character, which a test checks. It resolves the checkout and
      the file to their real paths and runs the read only on a regular file under the checkout.
   3. Not lifted: `capsule-file-text`, its interface export and the policy-pack gates' use of it, and the
      `:policy-pack/capsule-unreadable` message. Nothing on main would call `capsule-file-text` (rule 008); its
      callers are in the stack.
2. From #3276 (`feat/governed-explore-implement-capsule`), unchanged unless stated:
   1. `phase/file_context.clj`: `limited-entry`, `host-file-text` in place of `read-file-limited`, and
      `load-files-with`, which reads with a reader the caller supplies. `load-files-in-scope` reads through it.
   2. `phase/interface.clj`: `load-files-with`. `file_context_test`: the hunk for `host-file-text`.
   3. New `phase_software_factory/capsule_checkout.clj`: `capsule-target`, which is nil unless `:execution/mode`
      is `:governed` and the context has an execute-fn, an executor and an environment, and `load-files-in-scope`,
      which reads with `read-file-head` (item 3.4) in place of `read-file`. `read-file` and `rehydrate-files` are
      not lifted: nothing on main would call them.
   4. `implement_context.clj`: `resolve-existing-files`, which reads a governed run's files with
      `capsule-checkout/load-files-in-scope` and never takes the pack's, and the removal of
      `load-files-from-capsule`. `implement_test`: the removal of its `load-files-from-capsule` tests.
   5. The fixtures `local-sh`, `write!`, `with-checkouts` and `governed-ctx`, and
      `test-files-in-scope-are-loaded-from-the-capsule-checkout`, from #3276's `capsule_checkout_test.clj`. They
      are in `projects/miniforge/test`, as `capsule_checkout_shell_integration_test`, because the test spawns a
      shell for each file read and takes 93 to 380 ms warm.
3. Added here:
   1. `gate/git_change.clj`: `capsule-exec` (layer 0) runs a command in the capsule and catches with `try+`. An
      Error, or an interrupt anywhere in the cause chain, propagates through `resource-cleanup`'s `fatal-cause` and
      `propagate!`, which sets the thread's interrupt flag again. This is the pattern #3365 uses. #3275's reader
      read an interrupt or an Error carried as an exception's cause as a missing file, and gave nil for a bare
      interrupt, with the flag set. `gate/deps.edn` gains `resource-cleanup`; every project with `gate` already
      has it.
   2. `gate/git_change.clj`: `capsule-file-head` runs `checkout-file-script` with `head -c "$2"`, given the cap
      plus one, through `capsule-exec`. A large file never reaches the host whole, and the extra byte tells a file
      that must be cut from one that fits. `gate/interface.clj` exports it.
   3. `phase/file_context.clj`: `load-files-with` takes `:max-bytes-per-file`, a cap with no default. `byte-prefix`
      cuts the text to it at a UTF-8 character boundary, before the line cap. A cut by bytes marks `:truncated?`.
      The host loader passes no cap and is unchanged.
   4. `capsule_checkout.clj`: `max-bytes-per-file` is the implement phase's context-pack budget in characters over
      the file count, `(context-pack/phase-budget :implement)` × `context-pack/chars-per-token` ÷ `:max-files`.
      With the shipped limits that is 100000 × 4 ÷ 25 = 16000 bytes. `read-file-head` reads with `gate/capsule-file-head`.
      `load-files-in-scope` caps each file at opts' `:max-bytes-per-file`, by default `max-bytes-per-file`.
      `resolve-existing-files` passes no opts, so implement gets the default.
   5. `context-pack`: new `tokens.clj` holds `chars-per-token`, 4, the ratio `budget/estimate-tokens` used as a
      literal. `estimate-tokens` reads it and the interface exports it. It has its own namespace because
      `config.clj` is over the layer budget (SL003), so a change there fails the pre-commit lint.
      `repo-index.repo-map` keeps a second copy of the ratio, which this PR leaves alone.
   6. `phase/interface.clj`: `file-context-limits` exports `file-context-config/limits`, the limits #3380 reads
      from config. `load-files-with` merges the same map.
   7. New `gate/timeouts_config.clj` and `config/gate/timeouts.edn`: the capsule read deadline, 60000 ms, is set
      only in the file. `Timeouts` requires the key, a positive whole number of milliseconds; a missing key or a bad
      value throws when the namespace loads (`m/coerce`). `git_change/capsule-read-timeout-ms` reads it.
      release-executor's `timeouts_config` is the pattern, except that this one has no in-code value for a missing
      key. `gate/deps.edn` declares `metosin/malli` 0.16.4, as release-executor does; the gate had it through
      `schema`.
   8. `capsule-exec`: an exec fn that returns, rather than throws, with the thread's interrupt flag set, as the
      runtime's command transport does for an interrupted command (`deadline-command/run-child!`), now propagates
      the interrupt through `cleanup/propagate!`. It was read as a failed read, so a cancelled run's implement went
      on with its files missing.
   9. This PR's own tests catch with `try+`, per the exception-handling rule: the gate and the project test already
      use slingshot.
4. Before #3351, a DAG task's sub-workflow context has no `:execution/mode`. `capsule-target` is nil for it, and its
   implement reads the host placeholder worktree, through the pack or the disk, as on main today. #3351 gives DAG
   tasks the run's mode.

## Testing Plan

1. JVM, `components/gate`, `git_change_test`:
   1. `checkout-file-script`: with `cat`, #3275's `checkout-file-cat` character for character; with another read,
      the read runs only on a regular file under the checkout.
   2. `capsule-file-head`, through the fake capsule `git-fixtures/capsule-ctx`, a real `sh`, in a plain temp
      directory: a file past the cap gives the cap and one byte, and a link to a FIFO is not opened.
   3. `capsule-file-head` with an exec that throws: an ex-info caused by an interrupt, and a bare interrupt, rethrow
      it with the thread's flag set; an ex-info caused by an Error rethrows the Error; an ex-info with no fatal
      cause gives nil. An exec that sets the flag and returns a failed result: the interrupt is thrown, with the
      flag set.
   4. The deadline each capsule read gets is the one in the shipped `config/gate/timeouts.edn`.
2. JVM, `components/gate`, new `timeouts_config_test`: the shipped file's values are the ones loaded; a missing
   key, and a deadline of 0, -1, 1.5, `"60000"` or nil, are refused.
3. JVM, `components/phase`, `file_context_test`: the byte cap keeps text within it, cuts text past it, cuts before
   a two-byte and a three-byte character it would split, applies with the line cap, and does nothing when absent.
4. JVM, `components/phase-software-factory`, new `capsule_checkout_test`, with `gate/capsule-file-head` stubbed by
   one that reads a map as `head -c` would:
   1. The default cap times the file count fits the implement budget. A file of three times the cap is read with
      the cap, kept to it, and truncated. A file of exactly the cap is kept whole. A cap in opts replaces the
      default.
   2. `resolve-existing-files`: a governed run gets the capsule's files, a large one cut to the cap, and not the
      pack's. A host run gets the pack's file and reads nothing from the capsule.
5. JVM, `projects/miniforge`, new `capsule_checkout_shell_integration_test`: #3276's test, a local shell in a temp
   directory standing in for the capsule. Only files inside the checkout are read: a link out, a missing file,
   `..` and an absolute path are left out, under `:max-files` and `:max-lines-per-file`. Its reads now go through
   `capsule-file-head`, so the path checks are tested through the capped read.
6. Mutants:
   1. #3275's catch in `capsule-exec`.
   2. `capsule-file-head` reads with `cat`.
   3. `checkout-file-script` drops its read command.
   4. No character boundary in `byte-prefix`.
   5. A cut by bytes not marked `:truncated?`.
   6. No default cap in `load-files-in-scope`.
   7. A governed run takes the pack's files.
7. The gate, phase, phase-software-factory and context-pack suites.
8. stratum-lint check, then `--fix` on a copy. clj-kondo.
9. After Copilot's review of ab15006511, mutants against `git_change_test` and `timeouts_config_test`:
   1. `capsule-exec` ignores an interrupt the exec returns.
   2. The schema takes a deadline that is not positive.
   3. The schema takes a file without the deadline.
   4. `capsule-file-head` uses a deadline written in the code.

### Results

1. The changed namespaces, `git_change_test`, `file_context_test`, `capsule_checkout_test`,
   `capsule_checkout_shell_integration_test` and `implement_test`: 82 tests, 307 assertions, no failure.
2. The gate suite, 30 namespaces: 382 tests, 1661 assertions. The phase-software-factory suite, 39 namespaces: 381
   tests, 1456 assertions. The phase suite, 64 tests, 348 assertions, and context-pack, 11 tests, 29 assertions, ran
   before the last changes, which did not touch their sources. No failure. After the run, `file_context_test`'s
   lifted `reads-stay-in-the-worktree-test` was renamed `test-reads-stay-in-the-worktree`, with `given … → …`
   descriptions, per testing/standards.mdc; the pre-commit hook ran with it.
3. Warm timing, with other test jobs on the host: the gate's capped read 42 to 86 ms; the interrupt test 0.3 ms;
   the script test 0.1 ms; the byte cap 0.9 ms; the two stubbed component tests 1.0 to 4.8 ms; the shell
   integration test 93 to 380 ms.
4. Each mutant fails tests:
   1. #3275's catch: 3 failures, the wrapped interrupt, the bare interrupt and the wrapped Error.
   2. `cat` in place of `head -c`: 1 failure.
   3. The script dropping its read command: 2 failures.
   4. No character boundary: 3 failures.
   5. A cut by bytes not marked: 3 failures.
   6. No default cap: 4 failures.
   7. A governed run takes the pack's files: 2 failures.
5. stratum-lint: no finding, and `--fix` on a copy changes nothing. clj-kondo: no error or warning.
6. After merging main with #3380 (f98432d8b9):
   1. `git_change_test`, `capsule_checkout_test`, `capsule_checkout_shell_integration_test`, `implement_test`,
      `file_context_test` and `file_context_config_test`: 84 tests, 324 assertions, no failure.
   2. `gate` (34 namespaces): 397 tests, 1717 assertions. `phase` (11): 68 tests, 373 assertions.
      `phase-software-factory` (41): 387 tests, 1490 assertions. `context-pack`: 11 tests, 29 assertions. No
      failure.
   3. `poly check`: OK. stratum-lint: no finding. clj-kondo: no error or warning.
7. After Copilot's review of ab15006511:
   1. `git_change_test`, `timeouts_config_test`, `capsule_checkout_test`, `capsule_checkout_shell_integration_test`
      and `file_context_test`: 22 tests, 74 assertions, no failure. The new tests take 0.8 to 1.3 ms, warm; the
      capped read 57 ms.
   2. Mutants 9.1 to 9.4, run against `git_change_test` and `timeouts_config_test` (17 tests): 1, 2, 1 and 1
      failures.
   3. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
      warning.

## Deployment Plan

A new resource, `config/gate/timeouts.edn`, ships with the gate and sets the capsule read deadline, 60000 ms, as
the code did before; a missing or malformed file stops the gate namespaces loading. With the shipped
`config/phase/file-context.edn`, a governed implement's prompt holds at
most 25 files from the capsule's checkout, each at most 16000 bytes and 500 lines, none outside the checkout, and
none from the host worktree. The local task images have `realpath` and `head -c` (checked in both with
`podman run --pull=never --network=none`).

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 655/600 reportable lines. The PR was at 580 when Copilot's review of
ab15006511 found the capsule read deadline hard-coded, which rule 007 (config-as-data, hard-halt) forbids for a
timeout, and an interrupt the exec returns, instead of throwing, read as a missing file. Moving the deadline to
`config/gate/timeouts.edn`, with its schema and namespace, the interrupt check, their tests, and the tests'
switch to `try+` are the 75 lines over 580. They change code this PR adds, so they land with it.

## Related Issues/PRs

1. #3275 and #3276: the governed stack this code comes from. When the stack merges main:
   1. Its `capsule-file-text` must run through main's `capsule-exec`, and its `checkout-file-cat` be
      `(checkout-file-script "cat")`. With #3275's own catch it reads an interrupt carried as a cause as a missing
      file. A merge can take the stack's `capsule-file-text` as #3275 wrote it, so it needs a check by hand.
   2. Its `capsule_checkout.clj` must keep this PR's capped reader: `max-bytes-per-file`, `read-file-head`, and
      `load-files-in-scope` reading with `read-file-head` under the default cap. Its `read-file` and
      `rehydrate-files` come back with it. The file is an add/add conflict, and taking the stack's file as it is
      would drop the cap.
   3. `capsule_checkout_test.clj` is an add/add conflict too: keep this PR's two tests, `stubbed-ctx`,
      `with-capsule-files`, `repeated` and their requires. The stack's copy of
      `test-files-in-scope-are-loaded-from-the-capsule-checkout` duplicates
      `capsule_checkout_shell_integration_test`, so the stack drops its copy.
   4. `implement_context.clj`, `file_context.clj` and the interfaces: the lifted hunks are the stack's own. Main's
      `:max-bytes-per-file` hunk in `load-files-with` is kept, and so is main's name for `file_context_test`'s
      `test-reads-stay-in-the-worktree`.
   5. A comment on #3275 records the first two.
2. #3365 builds implement's context pack only from a host worktree at the capsule's commit. After this PR its
   governed files always come from the capsule; its check still decides whether the pack's repository map, index
   and search results are used.
3. #3377 passes a DAG task's own `:files-in-scope` to implement. This PR merges first.
4. Copilot's threads on #3365 that found the reader's gaps: 5055258994 and 5055259025.
5. #3380 reads the file-loading limits from config. It merged first, deleting `file-context/defaults`, so this PR
   merged main:
   1. `phase/file-context-limits` and `load-files-with`'s merge read `file-context-config/limits`.
   2. This PR's `load-files-in-scope`, which calls `load-files-with`, is kept over #3380's body. The ns docstring
      keeps this PR's text with #3380's sentence on where the limits come from, and takes #3380's require.
   3. The suites and `poly check` ran again on the merged tree; results are under Results.

## Checklist

- [x] A capsule file outside the checkout, or not a regular file, is not read
- [x] At most the cap and one byte of a file leave the capsule, and a cut file is marked `:truncated?`
- [x] The byte cap is derived from the implement budget and the file count
- [x] A governed implement does not use the pack's files
- [x] An Error or an interrupt from the capsule propagates, also as a cause or a returned result
- [x] The capsule read deadline is set only in `config/gate/timeouts.edn`, checked by a schema when it loads
- [ ] Every Copilot finding fixed or answered
