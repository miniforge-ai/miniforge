<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a governed review and release read implement's files from the capsule, within a cap

## Overview

A governed run's review and release now read implement's recorded files from the capsule's checkout, not from the
host worktree. Each file is read whole, with a bounded read: at most `:capsule/max-file-bytes` (16 MiB, in the new
`config/phase/capsule-reads.edn`) plus one byte. A file over the cap, or one that cannot be read there, is a refusal
that names the file. Review then does not run the reviewer, and release builds no release. A host run reads the host
worktree as before.

## Motivation

In a governed run the agent edits only the capsule's checkout (N11 §6.1), and nothing copies it back to the host
worktree. A completed implement records only the paths of the files it changed (`lightweight-curated-artifact`).
Review's `rehydrate-from-paths` and release's `rehydrate-committed-files` read those paths from the host worktree,
which holds the base. A governed review would judge the base instead of the change, without the files the agent
created, and a governed release would read the same base.

On main today no governed run reaches review. No workflow sets `:execution/write-session-files-fn`, so every
governed agent session is refused before its CLI starts (`session-files-refused`, #3211). The governed client wiring
(#3265) sets that writer, and from then on every governed run would reach review with the host's files. This PR
closes the gap first, so it merges before #3265.

The capsule is untrusted in governed mode. A read of a whole file of any size would let a large file planted in the
checkout fill the host JVM's heap, so each read is capped, and a file over the cap stops the phase instead of being
cut: neither phase works on part of a file.

## Changes in Detail

1. `config/phase/capsule-reads.edn` (new): `{:capsule/max-file-bytes 16777216}`. The value is
   `:kubernetes/max-output-bytes`, the most bytes the Kubernetes provider keeps from one file read out of an agent
   environment, for the same reason: a larger file fails instead of filling the heap. The largest file tracked in
   this repository on 2026-12-25 is 512,457 bytes.
2. `capsule_reads_config.clj` (new): `CapsuleReads`, a malli schema in which the key is required and is a whole
   number from 1 to `Integer/MAX_VALUE`. No Java String or byte array holds more, so a larger cap would mean nothing,
   and the reader asks `head -c` for one byte past the cap, which at `Long/MAX_VALUE` would overflow. #3406, not
   yet merged, gives the gate timeouts the same bound. `reads` loads the file and checks it with `m/coerce` when the
   namespace loads, so a bad value stops the phases loading. No value is set in code. This follows
   `gate/timeouts-config` from #3394. The component's `deps.edn` adds `ai.miniforge/config`.
3. `capsule_checkout.clj`: `rehydrate-files` is `agent/rehydrate-files` for a governed run. Each recorded path, with
   its action, is read from the capsule's checkout with `read-file-head` (#3394's `gate/capsule-file-head`, which
   reads only a regular file that resolves inside the checkout, under a deadline) at the cap. A deletion is not read.
   Any path that cannot be read gives an `:unavailable` anomaly naming the paths: a missing file, one that is not a
   regular file inside the checkout, and a read that fails, times out or throws alike, so a failed read is never
   taken for an absent file. Otherwise, any file over the cap in UTF-8 bytes gives an `:exhausted` anomaly naming the
   paths and the cap. A partial change is never returned.
4. `review_task.clj`:
   1. `rehydrate-from-paths` reads a governed run's paths through `rehydrate-files` and returns its anomaly.
   2. `resolve-implement-artifact` skips the two host-worktree fallbacks (git-status snapshots) for a governed run.
      With no files it returns a `:not-found` anomaly, so a reviewer handed nothing is not run.
   3. `carries-files?` counts an empty carried `:code/files` as no files for a governed run.
   4. `build-review-task` returns the anomaly as `:refusal`.
5. `review.clj`: `enter-review` returns a refusal as a failed result and does not invoke the reviewer.
6. `release_state.clj`: `rehydrate-committed-files` reads a governed run's paths through `rehydrate-files`. Its
   anomaly reaches `release-files!`, which throws it as it throws zero-files. The private `capsule-target` is removed:
   `capsule-checkout/capsule-target`, from #3394, is the same function.
7. Phase message catalog: `:capsule/unreadable-files`, `:capsule/files-over-cap` and `:capsule/no-recorded-files`.
   Each is the failed phase's error message. It names the files, and the cap where one applies, so the operator can
   see which file stopped review or release and why.
8. The host branches of `rehydrate-from-paths` and `rehydrate-committed-files` keep their plain `try` and
   `catch Exception`, moved unchanged under the new `if`. A `try+` there would hand an ex-info's data map to the
   selector, and a `catch Exception` would no longer catch it.
9. `release_committed_work_test.clj`: `recorded-files-carry-the-release-when-the-scan-fails-test` is a governed
   release, which now reads its recorded file from the capsule. The test stubs `capsule-checkout/read-file-head`
   with a read of its checkout, so it spawns no shell and stays a component test; the projects shell test runs the
   real reader.

The review and release parts come from #3275 (feat/governed-phases-capsule-checkout). #3275's whole-file reader
(`gate/capsule-file-text`, an unbounded `cat`) is replaced by #3394's bounded reader. #3275 drops its copies when it
merges main.

## Testing Plan

1. JVM, `components/phase-software-factory`, `capsule_checkout_test` (the capped read stubbed with one that reads a
   map, as `head -c` would): `test-a-governed-change-is-read-whole-or-refused`.
   1. The shipped cap is the one passed to the read.
   2. With the cap redefined to 4: files within it are read whole with their actions, a deletion is not read, and
      the action defaults to `:modify`.
   3. "abcde" is over the cap: an `:exhausted` anomaly with `{:paths ["src/big.clj"] :max-bytes 4}` and the
      catalog message. "ééé" is 3 characters and 6 bytes, so it is over the cap too.
   4. A path the read cannot serve: an `:unavailable` anomaly naming it, checked before the cap.
   5. `test-a-read-that-fails-is-refused-not-taken-for-a-missing-file`, with the real capped read: a capsule exec
      that fails or times out (`{:ok? false}`), exits nonzero for the file, or throws gives an `:unavailable`
      anomaly naming the file, as a missing file does. The same read answered gives the file.
2. `capsule_reads_config_test`: the shipped file's checked values are the ones loaded, and the cap is a positive
   whole number; a missing key, 0, -1, 1.5, a string and nil are refused. A cap of `Integer/MAX_VALUE` is taken; one
   more, and `Long/MAX_VALUE`, are refused.
3. `release_committed_work_test`: its tests, with the read stub in Changes 9.
4. JVM, `projects/miniforge`, `capsule_checkout_shell_integration_test`. A local shell in a temporary directory stands
   in for the capsule, so the reader's real script runs. Each test spawns a shell per read, so they sit with the
   project's tests.
   1. `test-a-governed-change-is-read-whole-from-the-capsule-checkout`: implement's paths give the capsule's edit
      and the file the agent created, with their actions, and a deletion is empty. Names the shell would split or
      read as an option, and a link inside the checkout, are read whole. A link out of the checkout and a missing
      file are refused as `:unavailable`, naming them. Under a 6-byte cap a 7-byte file is refused as `:exhausted`
      and a 6-byte one is read whole.
   2. `test-a-governed-review-reads-the-implement-artifact-from-the-capsule`: a paths-only artifact gives the
      capsule's files, with or without a host worktree path. With no recorded paths and no files, or an empty
      carried `:code/files` in each of the four places, the answer is `:not-found`, and the host git-status reads
      (stubbed to throw) are not called. Content implement carried is still used. A recorded file the capsule
      cannot read gives its anomaly.
   3. `test-a-governed-review-does-not-run-the-reviewer-on-part-of-the-change`: a recorded file missing from the
      checkout, and a file over a 6-byte cap. In both the reviewer is not invoked, and review fails with the
      refusal's message naming the file (and the cap).
   4. `test-a-governed-release-reads-committed-files-from-the-capsule`: a governed run's release carries the
      capsule's files, a host run's the host worktree's. A file over the cap throws `{:paths ["src/new.clj"]
      :max-bytes 6}`, and a recorded file the capsule no longer holds `{:paths ["src/new.clj"]}`, so no release
      is built.
5. Mutants, each applied in memory and run against the tests in items 1 to 4:
   1. M1, review reads the host in a governed run.
   2. M2, review keeps the host git-status fallbacks.
   3. M3, no `:not-found` anomaly when nothing is carried.
   4. M4, an empty carried `:code/files` counts as files.
   5. M5, the refusal is ignored and the reviewer runs.
   6. M6, unread paths are not refused (a partial change).
   7. M7a, the cap check is inclusive.
   8. M7b, the cap is not checked.
   9. M7c, the cap is counted in characters, not bytes.
   10. M8, release reads the host in a governed run.
   11. M9, the cap has no upper bound.
6. With the release, review, task-base and implement suites listed in the results.
7. stratum-lint check, then `--fix` on a copy. clj-kondo.

### Results

1. The listed suites with the new tests (15 namespaces): 181 tests, 787 assertions, 0 failures, 0 errors.
2. The new component tests take 0.2–0.6 ms, and the changed release test 83.6 ms. The four new shell
   tests take 128–256 ms, so they sit in `projects/miniforge/test`.
3. Mutants: all 11 killed, and with the source restored, 0 failures. Failing assertions per mutant: M1 9, M2 6, M3 5,
   M4 4, M5 6, M6 12, M7a 6, M7b 8, M7c 1, M8 3, M9 2.
4. stratum-lint: no finding before or after `--fix` on a copy. clj-kondo: no error or warning.

## Deployment Plan

No configuration change is needed: the new file ships the cap. A host run is unchanged. A governed run changes
once PR #3265 lets its agent sessions run: its review and release read the capsule. A governed change with a file
over 16 MiB, or with a recorded file the capsule no longer holds, then stops at review. The refusal is a failed result
with no review decision, which `leave-review` ends with the terminal `:review/reviewer-failed` verdict
(`review-convergence/reviewer-failed?`) and the refusal's message. To allow larger files, raise
`:capsule/max-file-bytes`.

Known limits:

1. The cap applies to each file, not to the whole change. The number of files is the change's own.
2. Implement's collection of the capsule's files (`file-artifacts/read-file-via-executor`) still reads each file with
   `cat`, bounded only by the 64 MiB `subprocess/max-captured-bytes` capture. That read is outside this PR.

## Related Issues/PRs

1. #3275: the source of the review and release parts. It drops its duplicates when it merges main.
2. #3394: the bounded capsule reader, `capsule-checkout`, and the read deadline config this PR builds on.
3. #3265: the governed client wiring. It must merge after this PR.
4. #3351: forwards a governed run's mode to its DAG tasks. Once #3265 lands, those tasks reach review too.
5. #3211: governed sessions need the session-file writer that #3265 supplies.

## Checklist

- [x] A governed review reads implement's recorded files from the capsule's checkout, never from the host worktree
- [x] A file over the cap, or one that cannot be read, stops review before the reviewer runs
- [x] A governed release reads the capsule the same way and builds no release on a refusal
- [x] The cap lives only in config, checked by a malli schema when the namespace loads
- [x] Each mutant listed in the Testing Plan is caught
- [ ] Every Copilot finding fixed or answered
