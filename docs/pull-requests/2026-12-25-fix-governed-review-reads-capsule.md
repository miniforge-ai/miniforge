<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a governed review and release read implement's files from the capsule, within a cap

## Overview

A governed run's review and release now read implement's recorded files from the capsule's checkout, not from the
host worktree. Each file is read whole, with a bounded read, within three limits in the new
`config/phase/capsule-reads.edn`: 16 MiB for one file, 64 MiB for the change, and 2000 files. A change past a limit,
or with a file that cannot be read there, is a refusal that names the file or the limit. Review then does not run the
reviewer, and release builds no release. A host run reads the host worktree as before.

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

The capsule is untrusted in governed mode, and the agent's work shapes the paths implement records. A read of whole
files of any size or number would let files planted in the checkout fill the host JVM's heap: one large file, or
thousands each just under a per-file cap. So each read is capped at what is left of both the file cap and the
change's total, the number of files is capped before any read, and a change past a limit stops the phase instead of
being cut: neither phase works on part of a change.

## Changes in Detail

1. `config/phase/capsule-reads.edn` (new), three limits, each with its reason in the file:
   1. `:capsule/max-file-bytes` 16777216 (16 MiB), the most bytes read of one file. It is
      `:kubernetes/max-output-bytes`, the most bytes the Kubernetes provider keeps from one file read out of an agent
      environment, for the same reason: a larger file fails instead of filling the heap. The largest file tracked in
      this repository on 2026-12-25 is 512,457 bytes.
   2. `:capsule/max-total-bytes` 67108864 (64 MiB), the most bytes read of one change, all its files together. It is
      `:subprocess/max-captured-bytes`, the most the host keeps from one subprocess's output, and over twelve times
      5,196,569 bytes, the most any one change on main had in the files it added or changed (7bd012ebaa).
   3. `:capsule/max-files` 2000, the most files one change may record, deletions included. It is over three times
      581, the most files any one change on main added or changed (7bd012ebaa). Implement's own records are not in
      the repository, so main's history stands in for them.
2. `capsule_reads_config.clj` (new): `CapsuleReads`, a malli schema in which every key is required and is a whole
   number from 1 to `Integer/MAX_VALUE`, one `::limit` in a local registry. No Java String or byte array holds
   more, so a larger limit would mean nothing, and the reader asks `head -c` for one byte past a byte limit, which at
   `Long/MAX_VALUE` would overflow. #3406, not yet merged, gives the gate timeouts the same bound. `reads` loads the
   file and checks it with `m/coerce` when the namespace loads, so a bad value stops the phases loading. No value is
   set in code. This follows `gate/timeouts-config` from #3394. The component's `deps.edn` adds
   `ai.miniforge/config`.
3. `capsule_checkout.clj`: `rehydrate-files` is `agent/rehydrate-files` for a governed run. Each recorded path, with
   its action, is read from the capsule's checkout with `read-file-bytes` (`gate/capsule-file-bytes`, Changes 10),
   which reads only a regular file that resolves inside the checkout, under a deadline, and returns the bytes read.
   A deletion is not read.
   1. More paths than `:capsule/max-files`: an `:exhausted` anomaly with `:limit :capsule/max-files`, before any
      read and before the actions are mapped to their paths.
   2. The paths are read in order, each at the smaller of `:capsule/max-file-bytes` and what is left of
      `:capsule/max-total-bytes`, counted in the bytes read. The first file past that cap stops the reading: an
      `:exhausted` anomaly naming the file under `:paths`, the limit under `:limit` and its value under
      `:max-bytes`. The limit named is the one that set the cap: a cap under `:capsule/max-file-bytes` is what was
      left of the total. The files after it are not read. A file's content is its bytes decoded as UTF-8.
   3. Any path read before that point that cannot be read gives an `:unavailable` anomaly naming the paths, ahead of
      2: a missing file, one that is not a regular file inside the checkout, and a read that fails, times out or
      throws alike, so a failed read is never taken for an absent file.
   4. A partial change is never returned.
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
7. Phase message catalog: `:capsule/unreadable-files`, `:capsule/file-over-cap`, `:capsule/change-over-total`,
   `:capsule/too-many-files` and `:capsule/no-recorded-files`. Each is the failed phase's error message. It names the
   files, and the limit where one applies, so the operator can see what stopped review or release and why.
8. The host branches of `rehydrate-from-paths` and `rehydrate-committed-files` keep their plain `try` and
   `catch Exception`, moved unchanged under the new `if`. A `try+` there would hand an ex-info's data map to the
   selector, and a `catch Exception` would no longer catch it.
9. `release_committed_work_test.clj`: `recorded-files-carry-the-release-when-the-scan-fails-test` is a governed
   release, which now reads its recorded file from the capsule. The test stubs `capsule-checkout/read-file-bytes`
   with a read of its checkout, so it spawns no shell and stays a component test; the projects shell test runs the
   real reader.
10. `gate/git_change.clj`: `capsule-file-bytes`, exposed in gate's interface, is #3394's `capsule-file-head` read
    with `base64-head` in place of `head -c`. The executors return stdout decoded as UTF-8, where each malformed
    byte becomes U+FFFD (3 bytes), so the decoded text's length is not the bytes read: a file that is not UTF-8
    would count up to three times its size, and a read cut inside a character would name the file limit when the
    total set the cap. `base64-head` writes the bytes `head -c` reads in base64, and the host decodes them, so each
    limit counts the bytes read. POSIX `sh` has no `pipefail`, so the script passes head's exit status out of the
    pipe and exits 0 only when head and base64 both did: a head that fails partway is a failed read, not a shorter
    file. Output that is not strict base64 once its line breaks are removed is a failed read too: the decoder refuses
    any character outside the alphabet instead of skipping it. Base64 is a third longer than the bytes, so a
    16 MiB file is under the 64 MiB capture limit; past that limit the exec fails and the read is refused. `base64`
    comes with coreutils, which every task image's Dockerfile installs. In an image without it the read fails, and
    the phase refuses the change.

The review and release parts come from #3275 (feat/governed-phases-capsule-checkout). #3275's whole-file reader
(`gate/capsule-file-text`, an unbounded `cat`) is replaced by #3394's bounded reader. #3275 drops its copies when it
merges main.

## Testing Plan

1. JVM, `components/phase-software-factory`, `capsule_checkout_test` (the capped read stubbed with one that reads a
   map, as `head -c` would): `test-a-governed-change-is-read-whole-or-refused`.
   1. The shipped cap is the one passed to the read.
   2. With the cap redefined to 4: files within it are read whole with their actions, a deletion is not read, and
      the action defaults to `:modify`.
   3. "abcde" is over the cap: an `:exhausted` anomaly with
      `{:limit :capsule/max-file-bytes :paths ["src/big.clj"] :max-bytes 4}` and the catalog message. "ééé" is 3
      characters and 6 bytes, so it is over the cap too, though its first 5 bytes decode to 3 characters.
   4. A path the read cannot serve: an `:unavailable` anomaly naming it, checked before the cap.
   5. `test-a-read-that-fails-is-refused-not-taken-for-a-missing-file`, with the real capped read: a capsule exec
      that fails or times out (`{:ok? false}`), exits nonzero for the file, or throws gives an `:unavailable`
      anomaly naming the file, as a missing file does. The same read answered gives the file.
   6. `test-a-change-past-the-file-count-is-refused-before-any-read`, with the real capped read and a capsule exec
      that counts its calls: under `:capsule/max-files` 2, three paths (one a deletion) give an `:exhausted` anomaly
      with `{:limit :capsule/max-files :max-files 2 :file-count 3}` and the catalog message, and the exec is not
      called. Three paths with actions that throw when realized are refused the same way. Two paths are each read.
   7. `test-a-change-past-the-total-stops-at-the-file-that-passes-it`: with a 4-byte file cap and a 6-byte total,
      4, 4 and 2 bytes stop at the second file with `{:limit :capsule/max-total-bytes :paths ["b.clj"]
      :max-bytes 6}`. The reads ask for 4 then 2 bytes, and the third file is not read. 4 and 2 bytes, exactly the
      total, are read whole.
   8. `test-a-total-used-up-exactly-reads-the-next-file-at-no-bytes`, with the real capped read and an exec that
      answers its `head -c N` from a map: after 4 and 2 bytes use up a 6-byte total, an empty file is taken, and the
      reads asked for 5, 3 and 1 bytes, so a read at 0 bytes is `head -c 1`. A one-byte file in its place is refused
      with `:limit :capsule/max-total-bytes`.
   9. `test-a-limit-counts-the-bytes-read-not-their-decoded-text`: with a 6-byte file cap and a 6-byte total, "ab"
      then "ééé" stop at "ééé" with `:limit :capsule/max-total-bytes`. The second read asked for 4 bytes, so its 5
      bytes end inside a character and decode to 7 bytes, more than the file cap. With a 4-byte file cap and a
      6-byte total, two files of three 0xFF bytes are taken: each decodes to 9 bytes, but counts 3.
   10. `gate/git_change_test`, `test-a-capsule-byte-read-gives-the-bytes-base64-carried`, with a stubbed exec:
       base64 wrapped over two lines gives the bytes it encodes. Output that is not base64, and base64 with a
       character outside its alphabet ("!!!!", "Y!Q=="), give nil.
2. `capsule_reads_config_test`: the shipped file has all three keys, each a positive whole number, and they are the
   ones loaded. For each key: missing, 0, -1, 1.5, a string and nil are refused, the other two keys set; a value of
   `Integer/MAX_VALUE` is taken, and one more and `Long/MAX_VALUE` are refused.
3. `release_committed_work_test`: its tests, with the read stub in Changes 9.
4. JVM, `projects/miniforge`, `capsule_checkout_shell_integration_test`. A local shell in a temporary directory stands
   in for the capsule, so the reader's real script runs. Each test spawns a shell per read, so they sit with the
   project's tests.
   1. `test-a-governed-change-is-read-whole-from-the-capsule-checkout`: implement's paths give the capsule's edit
      and the file the agent created, with their actions, and a deletion is empty. Names the shell would split or
      read as an option, and a link inside the checkout, are read whole. A link out of the checkout and a missing
      file are refused as `:unavailable`, naming them. Under a 6-byte cap a 7-byte file is refused as `:exhausted`
      and a 6-byte one is read whole. Four bytes that are not UTF-8 (`ff fe 00 61`) under a 4-byte cap are read
      whole: the real script's base64 output decodes to the bytes on disk.
   2. `test-a-governed-review-reads-the-implement-artifact-from-the-capsule`: a paths-only artifact gives the
      capsule's files, with or without a host worktree path. With no recorded paths and no files, or an empty
      carried `:code/files` in each of the four places, the answer is `:not-found`, and the host git-status reads
      (stubbed to throw) are not called. Content implement carried is still used. A recorded file the capsule
      cannot read gives its anomaly.
   3. `test-a-governed-review-does-not-run-the-reviewer-on-part-of-the-change`: a recorded file missing from the
      checkout, and a file over a 6-byte cap. In both the reviewer is not invoked, and review fails with the
      refusal's message naming the file (and the cap).
   4. `test-a-governed-release-reads-committed-files-from-the-capsule`: a governed run's release carries the
      capsule's files, a host run's the host worktree's. A file over the cap throws
      `{:limit :capsule/max-file-bytes :paths ["src/new.clj"] :max-bytes 6}`, and a recorded file the capsule no
      longer holds `{:paths ["src/new.clj"]}`, so no release is built.
   5. `test-a-read-whose-head-fails-is-refused-not-taken-as-a-shorter-file`: a `head` first on the PATH writes two
      bytes, then exits 1. The read is refused as `:unavailable`, naming the file.
5. Mutants, each applied in memory and run against the tests in items 1 to 4:
   1. M1, review reads the host in a governed run.
   2. M2, review keeps the host git-status fallbacks.
   3. M3, no `:not-found` anomaly when nothing is carried.
   4. M4, an empty carried `:code/files` counts as files.
   5. M5, the refusal is ignored and the reviewer runs.
   6. M6, unread paths are not refused (a partial change).
   7. M7a, the cap check is inclusive.
   8. M7b, the cap is not checked.
   9. M7c, the cap is counted in the decoded text's characters, not the bytes read.
   10. M8, release reads the host in a governed run.
   11. M9, the limits have no upper bound.
   12. M10, the file count is not checked.
   13. M11, the total is not checked: each file is read at the file cap.
   14. M12, reading goes on past the file that stops the change.
   15. M13, every file past its cap is named as past the file cap.
   16. M14, a read asks for at least one byte when the total is used up.
   17. M15, the limit named is chosen by the decoded text's UTF-8 length, as before Changes 10.
   18. M16, the bytes read are counted as their decoded text's UTF-8 length.
   19. M17, head's exit status is not checked: only base64's counts.
   20. M18, output that is not base64 is taken as an empty file.
   21. M19, the MIME decoder, which skips characters outside the alphabet, decodes the output.
   22. M20, the actions are mapped to their paths before the file count is checked.
6. With the release, review, task-base and implement suites listed in the results.
7. stratum-lint on the changed files (`bb lint:stratum-files`), whose autofix runs in place. clj-kondo.

### Results

On the tree merged with main c9aa09b48a:

1. The listed suites with the new tests (16 namespaces): 205 tests, 899 assertions, 0 failures, 0 errors.
2. Each test's fastest of three runs in one JVM: the new component tests take 0.1–1.4 ms. The five new
   shell tests take 176–376 ms. Each spawns a shell per read, so they sit in `projects/miniforge/test`.
   The changed release test, `recorded-files-carry-the-release-when-the-scan-fails-test`, takes 94.2 ms in
   this run, 79–92 ms in earlier ones on a less loaded host; `governed-success-release-scans-the-capsule-checkout-test`
   beside it, which this PR does not change, takes 79.0 ms. The change adds no shell to it: its capsule read
   is stubbed.
3. Mutants: all 22 killed, and with the source restored, 0 failures. Failing assertions per mutant: M1 9, M2 6, M3 5,
   M4 4, M5 6, M6 13, M7a 21, M7b 13, M7c 2, M8 3, M9 6, M10 5, M11 9, M12 1, M13 4, M14 3, M15 1, M16 2, M17 1,
   M18 3, M19 2, M20 1.
4. stratum-lint: no finding. Its autofix put `past-limit` in Layer 1 and `rehydrate-files` in Layer 2 of
   `capsule_checkout.clj`, both new in this PR. clj-kondo: no error or warning.

## Deployment Plan

No configuration change is needed: the new file ships the limits. A host run is unchanged. A governed run changes
once PR #3265 lets its agent sessions run: its review and release read the capsule. A governed change with a file
over 16 MiB, more than 64 MiB in all, more than 2000 files, or a recorded file the capsule no longer holds then stops
at review. The refusal is a failed result with no review decision, which `leave-review` ends with the terminal
`:review/reviewer-failed` verdict (`review-convergence/reviewer-failed?`) and the refusal's message. To allow a larger
change, raise the limit the message names in `capsule-reads.edn`.

Known limits:

1. The limits bound what review and release read from the capsule. They do not bound what implement records, so a
   change past them stops at review instead of being cut.
2. Implement's collection of the capsule's files (`file-artifacts/read-file-via-executor`) still reads each file with
   `cat`, bounded only by the 64 MiB `subprocess/max-captured-bytes` capture. That read is outside this PR.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past the 600-line budget fix a Copilot review finding on this PR's own change.

The PR was at 502 reportable lines before thread 5059102675. That thread found that the limits counted the decoded
text, not the bytes read. Changes 10 and the tests in Testing Plan 1.9, 1.10, 4.1 and 4.5 fix it, which takes the PR
past 600. Thread 5059321894 then found that the decoder skipped characters outside the alphabet; the strict decoder
in Changes 10 and its cases in Testing Plan 1.10 fix that. Thread 5059445455 found that `rehydrate-files` mapped
the actions to every path before refusing a change past `:capsule/max-files`; the map is now built after the count
is accepted (Testing Plan 1.6). All three change this PR's own reader, so they stay in it.

## Related Issues/PRs

1. #3275: the source of the review and release parts. It drops its duplicates when it merges main.
2. #3394: the bounded capsule reader, `capsule-checkout`, and the read deadline config this PR builds on.
3. #3265: the governed client wiring. It must merge after this PR.
4. #3351: forwards a governed run's mode to its DAG tasks. Once #3265 lands, those tasks reach review too.
5. #3211: governed sessions need the session-file writer that #3265 supplies.

## Checklist

- [x] A governed review reads implement's recorded files from the capsule's checkout, never from the host worktree
- [x] A change past a file, total or file-count limit, or with a file that cannot be read, stops review before the
  reviewer runs
- [x] A governed release reads the capsule the same way and builds no release on a refusal
- [x] The limits live only in config, checked by a malli schema when the namespace loads
- [x] Each mutant listed in the Testing Plan is caught
- [ ] Every Copilot finding fixed or answered
