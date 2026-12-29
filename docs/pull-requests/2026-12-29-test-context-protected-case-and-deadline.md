<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(mcp-context-server): run every link case on macOS, and time the git deadline

## Overview

Three changes to the context server's protected tests, `context_protected_test.clj`, and a helper in their
fixtures. One source change: `git-lines` starts git through a new private function, `start-git`, so that the
test can keep the process it starts. Its behaviour is unchanged.

1. `test-links-to-them-are-refused` links `.cursor/CLI.json` and later `.Cursor/cli.json`, and `OpenCode.json` and
   later `opencode.json`, in one repository. On a case-insensitive file system, macOS's default, each pair names
   one file, so the second `link!` throws `FileAlreadyExistsException`. Every testing block after it in that test
   never ran there; Linux CI, whose file systems tell the names apart, ran them. The two letter-case blocks move
   to tests of their own, each with its own repository.
2. The case where git waits on its config with no end checked only that the write is refused. It now also checks
   that the refusal comes within 5 s, with `git-deadline-ms` redefined to 300. Before, a `git-lines` that waited
   10 s in place of reading `git-deadline-ms` passed, and one with no deadline at all would have left the test
   waiting with no end. Now the write runs in a future, and the test frees git from its wait afterwards, so either
   one fails it.
3. The letter-case config file test now also writes a file beside the targets it links, and requires that write
   to succeed. Without it, the tests of this PR's first commit passed with code that refused every write once such
   a link exists.

## Motivation

PR #3646 moves the protected check's git code to `context-cache.git-dirs`. Its doc records both gaps: the macOS
error, which main's test has too, and that the mutant where `git-lines` ignores `git-deadline-ms` changes no
assertion. A test that throws partway runs none of its later blocks, so on macOS seven blocks and the rest of the
`.Cursor` block never ran: links below the session directory, a link to a config directory of another kind, one
where a config file's name leads, one out of the worktree, a directory that cannot be listed, a tree too large to
read, and a dangling link out of the worktree.

## Changes in Detail

1. `test-links-to-them-are-refused` loses two testing blocks, each moved, its text unchanged, to a new test:
   1. `test-a-config-file-by-another-letter-case-is-refused`: links `.cursor/CLI.json` and `OpenCode.json`. A
      comment says why it and the next test have their own repository.
   2. `test-a-config-directory-by-another-letter-case-is-refused`: links `.Cursor/cli.json` and `.codex`.
   3. The fixture `with-repository` runs for each test, so each new test has a repository of its own.
   4. The first of them, after its links, writes `cfg/notes.md`, beside the targets, and requires that write not
      to be an error.
   5. The second makes `.cursor` after linking `.Cursor/cli.json`, so where case tells names apart both directories
      exist, as in main's single test.
   6. Where case tells `.cursor` and `.Cursor` apart (`Files/isSameFile` is false), the second test then also links
      `.cursor/CLI.json` and requires both targets, `cfg/cli.json` and `cfg/cursor-cli.json`, to be refused. In
      main's single test that link was still there when `cfg/cursor-cli.json` was checked, so a lookup that kept one
      of two links by the same name in any letter case, and dropped the other, failed it. Only CI's Linux run
      checks this: this Mac ignores case, and no local container could run the tests (see Results).
2. `test-metadata-git-keeps-elsewhere-is-refused`, the case "given a config git waits on with no end":
   1. The write runs in a `future`. The test waits up to 5000 ms for it, and a new assertion requires the result
      to come in that time. The deadline is 300 ms, and the write runs one git command.
   2. The `finally` runs `release-fifo!`, which frees the FIFO the config includes, so a write still waiting on
      git ends, and a late write fails the assertions instead of leaving its git waiting.
   3. The `finally` then cancels the future, in a nested `finally`, so the cancel runs even when `release-fifo!`
      throws. If `release-fifo!`'s tries run out with the write still waiting, that interrupts it, and `git-lines`
      kills its git on the way out.
   4. The test redefines `git-dirs/start-git` to call the original and keep each process it returns. A new
      assertion requires at least one, so the check below cannot pass with no git in the list. Only the write's
      own git is kept, so no other child process can stand in for it.
   5. Each git kept must have exited within 2000 ms of the write returning. Then, in a `finally`,
      `release-fifo!` frees any that has not, so it exits by itself, and the future is cancelled. The test signals
      no process.
3. `release-fifo!`, new in `context_protected_fixtures.clj`: while the future is not done or one of the given
   processes has not exited, at most 20 times, it opens the FIFO for reading and writing, waits up to 200 ms for
   them, closes the FIFO, and waits up to 1000 ms more. Opening a FIFO for both does not block. A git blocked
   opening it for reading then goes on and reads end of file. It returns at once when nothing is left waiting.
   Beside it, `exited?` waits up to a given time for a process to exit.
4. `start-git`, new in `git_dirs.clj`: starts the git a process builder describes and returns its process.
   `git-lines` calls it inside the same `try` that turns an `IOException` into nil.
5. Layers: the new tests, `exited?` and `start-git` call no function defined in their own file, so stratum-lint
   labels them 0, like the other tests and Layer 0 fixtures and functions. `release-fifo!` calls `exited?`, so it
   is 1, with the file's other Layer 1 fixtures. It relabels nothing.

## Testing Plan

1. The protected tests on the JVM, root `-M:dev:test`, and under babashka from the server's `bb.edn` with `test`
   added to the classpath.
2. Seven mutants, in memory:
   1. S3: `git-lines` waits 10000 ms in place of reading `git-deadline-ms`.
   2. N1: `git-lines` waits for git with no deadline: `(.waitFor git)`.
   3. P-large: `linked-config?` reads a protected tree whole, whatever its size: `(< max-protected-dirs (count
      seen))` becomes `false`. Only the large-tree block, one of those macOS skipped, checks this.
   4. C2: `linked-config?` refuses every write once a top-level link, not itself a protected path, names one by
      another letter case, as `OpenCode.json` does.
   5. K1: `git-lines` no longer kills git: `(finally (.destroyForcibly git))` becomes `(finally nil)`.
   6. C0: the test's wrapper of `start-git` keeps no process.
   7. D1: `linked-config?` drops a listed entry whose path, in lower case, it has listed already, so of
      `.cursor/CLI.json` and `.Cursor/cli.json` it follows only the first.
3. U1 and U2, run on head 63b7293aae, checked the polling helpers this change removes (Results, item 7).

### Results

On #3646's head 4adf38ae52, on macOS, with this change and without it:

1. With it, on the JVM and under babashka alike: 7 tests, 134 assertions, no failure, no error.
2. Without it, #3646's test: 5 tests, 116 assertions passed and one error, the `FileAlreadyExistsException` above.
   The 18 more assertions are the 15 in the blocks that never ran, the new timing assertion, the new write and
   the check that git has exited.
3. Mutants:
   1. S3, on the JVM and under babashka: with this change, three failures, all in the case of a config git waits
      on: the result is late, so it is not a refusal, and git has not exited 2 s after; 11.9 s on the JVM. With
      #3646's test, no assertion changes.
   2. N1, on the JVM and under babashka: with this change, the same three failures, and the test ends; 12.5 s on
      the JVM. It was not run against #3646's test or this PR's first commit, which would wait with no end.
   3. P-large, on the JVM and under babashka: with this change, one failure, in the large-tree block. With #3646's
      test, no assertion changes.
   4. C2: with this change, on the JVM and under babashka, one failure, the new write. With this PR's first commit,
      5220c057ed, under babashka, every assertion passes.
   5. K1, on the JVM and under babashka: one failure, "git has exited within 2 s of the write returning"; 6.9 s
      on the JVM. After each run `ps` lists no git process with `--absolute-git-dir` among its arguments.
   6. With the source restored, no failure.
4. Times on the JVM, in an earlier job's runs before and after the mutants: the two new tests 104–149 ms;
   `test-links-to-them-are-refused`, which now runs every block, 1332–2816 ms, against 164–190 ms in an earlier
   run on #3646's test, when it stopped at the error; the file's other tests 75–2341 ms. Under babashka the new
   tests took 131–308 ms; the host's one-minute load average was 41 when those runs ended. Earlier runs, before
   the new write, timed the new tests at 59–143 ms on the JVM. Those 100 ms or more stay in
   `bases/mcp-context-server/test` with the tests they came from; this PR moves no test.
5. clj-kondo, the cljfmt check and stratum-lint find nothing in the changed files.
6. After merging main at 05364fcc4a, which adds #3651's two tests to the file, on the JVM and under babashka
   alike: 9 tests, 137 assertions, no failure. S3 and N1 three failures each and K1 one, the same as above, and
   K1's is still "git has exited within 2 s of the write returning". With the source restored, no failure.
7. With `processes-during`, on the merged tree, on the JVM and under babashka alike: 9 tests, 138 assertions, no
   failure. S3 and N1 three failures each, K1 one, "git has exited within 2 s of the write returning", and U1 one,
   "the write's git was seen while the write ran". Under U2 every assertion passes. With the source restored, no
   failure, and `ps` lists no git process with `--absolute-git-dir` among its arguments.
8. The stuck-git test's wall time before and after `processes-during`: under babashka, three runs each,
   1149–1231 ms before and 1374–1595 ms after; on the JVM, two runs each, 1199–1339 ms before and 1362–1469 ms
   after. In the same JVM runs `test-links-to-them-are-refused`, which this change does not touch, took 739–751 ms
   and 836–1006 ms, so the host's load accounts for part of the rise.

9. With `start-git`, on head 63b7293aae plus this change, on macOS, on the JVM and under babashka alike: 9 tests,
   138 assertions, no failure. S3 and N1 three failures each, K1 one, "git has exited within 2 s of the write
   returning", and C0 one, "the write started git". D1 changes no assertion here, as expected: this Mac ignores
   case, so the block it would fail does not run. With the source restored, no failure, and `ps` lists no git
   process with `--absolute-git-dir` among its arguments.
10. The stuck-git test under babashka, six runs: 1175–1362 ms, against 1374–1595 ms with `processes-during`. On
    the JVM, 1199 ms and 1648 ms in the runs before and after the mutants.
11. A local Linux container could not run the tests: the only Linux babashka on disk is built for x86-64, and the
    container host is arm64 with no emulation. So the block for the second link ran only in CI's Linux job, and
    D1 was not run where it should fail.

## Deployment Plan

Test-only. Nothing needs setting.

## Related Issues/PRs

1. #3646, merged as 37111f655d, records both gaps in its doc. This PR was stacked on it and now targets main,
   which is merged into this branch.

## Checklist

1. [x] `test-links-to-them-are-refused` runs every block on macOS.
2. [x] Each moved block's text is unchanged.
3. [x] S3 and P-large fail this test and pass #3646's on macOS; N1, C2, K1 and C0 fail this test.
4. [ ] The block for the second link runs only in CI's Linux job; D1 was not run there.
5. [ ] Copilot review.
