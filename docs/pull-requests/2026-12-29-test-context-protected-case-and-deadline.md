<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(mcp-context-server): run every link case on macOS, and time the git deadline

## Overview

Two changes to the context server's protected tests, `context_protected_test.clj`. No source changes.

1. `test-links-to-them-are-refused` links `.cursor/CLI.json` and later `.Cursor/cli.json`, and `OpenCode.json` and
   later `opencode.json`, in one repository. On a case-insensitive file system, macOS's default, each pair names
   one file, so the second `link!` throws `FileAlreadyExistsException`. Every testing block after it in that test
   never ran there; Linux CI, whose file systems tell the names apart, ran them. The two letter-case blocks move
   to tests of their own, each with its own repository.
2. The case where git waits on its config with no end checked only that the write is refused. It now also checks
   that the refusal comes within 5 s, with `git-deadline-ms` redefined to 300. Before, a `git-lines` that waited
   10 s in place of reading `git-deadline-ms` passed.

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
2. `test-metadata-git-keeps-elsewhere-is-refused`, the case "given a config git waits on with no end": the write is
   timed with `System/nanoTime`, and a new assertion requires it to end within 5000 ms. The deadline is 300 ms, and
   the write runs one git command.
3. Layers: the new tests call only the fixtures namespace, so stratum-lint labels them 0, like the other tests in
   the file.

## Testing Plan

1. The protected tests on the JVM, root `-M:dev:test`, and under babashka from the server's `bb.edn` with `test`
   added to the classpath.
2. Two mutants, in memory, run against this test and against #3646's:
   1. S3: `git-lines` waits 10000 ms in place of reading `git-deadline-ms`.
   2. P-large: `linked-config?` reads a protected tree whole, whatever its size: `(< max-protected-dirs (count
      seen))` becomes `false`. Only the large-tree block, one of those macOS skipped, checks this.

### Results

On #3646's head 4adf38ae52, on macOS, with this change and without it:

1. With it, on the JVM and under babashka alike: 7 tests, 132 assertions, no failure, no error.
2. Without it, #3646's test: 5 tests, 116 assertions passed and one error, the `FileAlreadyExistsException` above.
   The 16 more assertions are the 15 in the blocks that never ran, and the new timing assertion.
3. Mutants, on the JVM and under babashka alike:
   1. S3: with this change, one failure, the timing assertion; 13.0 s on the JVM. Without it, no assertion
      changes.
   2. P-large: with this change, one failure, in the large-tree block. Without it, no assertion changes.
   3. With the source restored, no failure.
4. Times of the two new tests: 59–143 ms on the JVM, 143 ms only on the first run, and 53–83 ms under babashka.
   `test-links-to-them-are-refused` now runs every block and takes 735–1345 ms, against 164–190 ms on the JVM when
   it stopped at the error. The file's other tests take 49–1383 ms. Those of 100 ms or more were in
   `bases/mcp-context-server/test` on main already; this PR moves none of them.
5. clj-kondo, the cljfmt check and stratum-lint find nothing in the changed file.

## Deployment Plan

Test-only. Nothing needs setting.

## Related Issues/PRs

1. Stacked on #3646, whose doc records both gaps; it retargets main when #3646 merges.

## Checklist

1. [x] `test-links-to-them-are-refused` runs every block on macOS.
2. [x] Each moved block's text is unchanged.
3. [x] S3 and P-large fail this test and pass #3646's on macOS.
4. [ ] Copilot review.
