<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): release's capsule scans read within the capsule read limits

## Overview

Release's scans of a governed run's capsule checkout (the dirty files `git status` lists, and the files committed
beyond the task base) now read each file within `config/phase/capsule-reads.edn`'s limits. These are the limits
review and release already use for implement's recorded files (#3438): 16 MiB for one file, 64 MiB for the change,
and 2000 files. Each read is capped and counted in the bytes read. A scan past a limit stops with an `:exhausted`
anomaly that names the file and the limit. A host scan reads as before.

## Motivation

PR #3438 bounds what review and release read of the files implement recorded. Release has two more capsule reads: the
scans that decide whether to skip and, when implement recorded no files, what to release. Both read every listed file
with `cat`, so the limits did not apply to them. This PR applies the same limits to both, so all of release's reads
of the capsule checkout are bounded as review's are. It lands before the governed client wiring (#3265).

## Changes in Detail

1. `release_scan.clj`:
   1. `capsule-reader` reads at most `max-bytes` plus one byte, through gate's `base64-head`, and returns
      `{:content s :byte-count n}` or `{:failure f}`. Its own checks stay as they were: a symlink, or a path that
      exists but is not a regular file, reads as empty and is not followed. A missing file, or a read that fails
      partway, is a failure. Output that does not decode as base64 is a failure with the new catalog message
      `:release/capsule-read-undecodable`. The count is the bytes read, not the decoded text's length.
   2. `host-reader` takes the same two arguments and reads the whole file, as before.
   3. `read-entries` takes `limits`, capsule-reads.edn's for a capsule scan and nil for a host scan. With limits:
      1. More entries than `:capsule/max-files` are refused before any read.
      2. Each file is read at the smaller of `:capsule/max-file-bytes` and what is left of `:capsule/max-total-bytes`.
      3. The first file past that cap stops the scan with `capsule-checkout/past-cap`'s anomaly, which names the
         limit that set the cap. The files after it are not read.
      4. A read failure before that point is still the scan's failure, as before (the first entry's anomaly).
   4. `read-entry` returns the entry with its byte count.
2. `release_worktree.clj`: `scan-io` gives a capsule scan capsule-reads.edn's limits and a host scan none.
   `committed-since-base` and `git-dirty-files-capsule` pass them to `read-entries`.
3. `capsule_checkout.clj`: the two refusals `rehydrate-files` builds are public, so both readers name a limit the
   same way. `too-many-files` gives the file-count refusal. `past-cap` gives the refusal for a file past its cap,
   naming the total when the cap was what was left of it; it replaces the private `past-limit`. `rehydrate-files`
   calls both and is otherwise unchanged.
4. `gate`: `decode-base64`, split out of `capsule-file-bytes`, and `base64-head` are in gate's interface, so
   release's reader uses the same read and decoder: the strict decoder #3438 uses, once the line breaks are removed.
5. Message catalog: `:capsule/too-many-files` now reads "The change holds {file-count} files", since release's scan
   lists files that implement did not record. `:release/capsule-read-undecodable` is new.

The capsule scan's first listing (`git status --porcelain -uall -z`, or the committed scan's `git diff --raw -z`) is
already bounded. The OCI and Kubernetes executors stop a command whose output passes `:subprocess/max-captured-bytes`
and report exit 141 with no output, so `capsule-runner`'s nonzero-exit check makes it a failed scan, not a short list.
A new test pins this.

## Testing Plan

1. JVM, `components/phase-software-factory`, `release_file_scan_test`:
   1. `test-a-capsule-scan-reads-within-the-capsule-limits`, with an exec that lists the files and answers each read's
      `head -c N` in base64 from a map:
      1. Within the limits, the files are read whole, and the reads ask for 5, 5 and 3 bytes: what is left, plus one.
      2. Past a 3-byte file cap, the scan is refused, naming the first file and `:capsule/max-file-bytes`. Only one
         read runs.
      3. Past a 6-byte total, the scan is refused at the second file, naming `:capsule/max-total-bytes`.
      4. Past `:capsule/max-files` 2, three files are refused before any read.
      5. Two files of three 0xFF bytes fit a 4-byte file cap and a 6-byte total. Their decoded text would count 9
         bytes each.
      6. "ab" then "ééé", under a 6-byte file cap and a 6-byte total, are refused past the total.
   2. `test-a-capsule-read-or-listing-that-cannot-be-trusted-fails-the-scan`: a `git status` stopped at the capture
      limit (exit 141, no output) is a `:release/git-status-failed` anomaly. A read whose output is not base64 is
      one too, with the new message.
   3. The existing capsule-scan tests, with the read's stub prefix and base64 output updated.
2. `release_committed_work_test`: the reader tests with the two-argument readers, and the capsule reader's
   `:byte-count`.
3. JVM, `projects/miniforge`, `capsule_checkout_shell_integration_test`,
   `test-a-release-scan-reads-the-capsule-in-bytes-and-refuses-a-failed-read`: a capsule scan of a real git checkout
   through `sh -c`. Four bytes that are not UTF-8 are read whole under a 4-byte file cap. A `head` first on the PATH
   that writes two bytes, then exits 1, fails the scan.
4. The `capsule_checkout_test` and gate tests from #3438 run unchanged against the refactored `rehydrate-files` and
   `capsule-file-bytes`.
5. Mutants, each applied in memory and run against the tests in items 1 to 4:
   1. R1, the dirty capsule scan reads with no limits.
   2. R2, the committed scan gives a capsule no limits.
   3. R3, the file count is not checked.
   4. R4, the total is not checked: each read asks for the file cap.
   5. R5, a read past its cap is taken.
   6. R6, the bytes read are counted as their decoded text's UTF-8 length.
   7. R7, output that is not base64 reads as an empty file.
   8. R8, a symlink is read through.
   9. R9, the read is `head -c` piped through `base64` with head's exit status not checked.
   10. R10, every file past its cap is named as past the file cap (`capsule-checkout/past-cap`).
   11. R11, the scan goes on past the file that stops it.
   12. R12, `capsule-checkout/too-many-files` never refuses.
   13. R13, `gate/decode-base64` uses the MIME decoder, which skips characters outside the alphabet.
   14. R14, `rehydrate-files` maps the change's actions before the file count is checked.
6. With the release, review and capsule suites listed in the results.
7. stratum-lint on the changed files. clj-kondo.

### Results

On the tree merged with main 55014b039a:

1. The listed suites with the new tests (14 namespaces): 201 tests, 899 assertions, 0 failures, 0 errors.
2. Each test's fastest of three runs in one JVM: the two new component tests take 0.6 and
   0.1 ms. The new shell test takes 582 ms; it runs git and a shell, so it sits in
   `projects/miniforge/test`.
3. Mutants: all 14 killed, and with the source restored, 0 failures. Failing assertions per mutant: R1 9, R2 1, R3 2,
   R4 4, R5 6, R6 3, R7 2, R8 2, R9 2, R10 6, R11 1, R12 7, R13 2, R14 1.
4. stratum-lint on the changed files: no finding, and no definition relabeled. clj-kondo: no error or warning.

## Deployment Plan

No configuration change. A host run is unchanged. A governed run's release scan stops with the refusal's message when
the capsule's changed files pass a limit. To allow a larger change, raise the limit the message names in
`capsule-reads.edn`.

## Related Issues/PRs

1. #3438, merged as 55014b039a: the capsule read limits and gate's byte read this PR builds on. This PR merges main
   after it. `rehydrate-files` keeps this PR's shared `too-many-files` refusal and #3438's last fix, which builds the
   map of actions only once the file count is accepted; R14 checks that.
2. #3265: the governed client wiring. It merges after this PR.

## Checklist

- [x] Release's capsule scans read each file within capsule-reads.edn's limits, counted in bytes read
- [x] A scan past a limit stops with a refusal naming the file and the limit
- [x] A capsule listing past the capture limit fails the scan
- [x] A host scan reads as before
- [x] Each mutant listed in the Testing Plan is caught
- [ ] Every Copilot finding fixed or answered
