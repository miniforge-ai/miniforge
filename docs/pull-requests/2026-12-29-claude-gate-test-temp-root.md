<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): gate test paths go under one directory the JVM deletes at exit

## Overview

The gate tests' `temp-git-repo` fixture made a git repository in the system temp directory on every call and never
deleted it. The fixture's other temporary paths leaked the same way. They now all go under one run root, which a
shutdown hook deletes when the JVM exits.

Base branch: `main`.

## Motivation

- 22 test files require `ai.miniforge.gate.git-fixtures`, and nothing deleted the paths it made.
- One Linux host runs the full suite in each dogfood verify round. When this PR was written, its `/tmp` held 3,412
  `mf-gate-test*` directories, about 780 MB.
- The disk on that host filled during a dogfood run. Tests then failed for lack of space, and events from the run were
  lost.

## Changes in Detail

| File | Change |
|------|--------|
| `components/gate/test/ai/miniforge/gate/temp_dirs.clj` | New test namespace. On first use it makes a run root in the system temp directory, named `mf-gate-run*`, and registers `cleanup-hook` as a JVM shutdown hook. `temp-dir!` and `temp-file!` make paths under that root. |
| `components/gate/test/ai/miniforge/gate/git_fixtures.clj` | `temp-git-repo`, `failing-find-env`, `outside-file!` and `outside-dir!` make their paths with `temp-dirs/temp-dir!` and `temp-dirs/temp-file!`. Their name prefixes are unchanged. |
| `components/gate/test/ai/miniforge/gate/temp_dirs_test.clj` | Two tests: the fixtures' paths share one parent in the system temp directory, and running the cleanup hook deletes a root without deleting what its links point to. |

- `cleanup-hook` deletes with `babashka.fs/delete-tree`, which does not follow symbolic links. The fixtures link to
  files and directories outside each checkout, so a delete that followed links could remove their targets.
- The run root lives in its own namespace because `temp-git-repo` is in Layer 0 of `git_fixtures.clj`, with two layers
  built on it. A root defined in that file would put `temp-git-repo` in Layer 1, and the file would have four layers.
- Outside files and directories are now siblings of the checkouts under the run root. They are still outside every
  checkout.
- `poly test` loads the namespace once in each project's classloader, so each project makes its own run root. clj-poly
  0.2.21 does not close those classloaders and ends with `System/exit`, so every hook runs when it exits.
- A JVM that is killed runs no shutdown hook, so its run root stays. The `mf-gate-run` prefix says which tests made it.
- Not changed: six other gate tests that call `Files/createTempDirectory` themselves, and other components' fixtures.

## Testing Plan

- `temp-dirs-test` and the 17 gate test namespaces that require the fixture pass together: 203 tests, 849 assertions.
- With main's `git_fixtures.clj` and the new test, `test-fixture-paths-share-one-run-root` fails.
- After the test JVM exits, no `mf-gate-run*` directory is left, and no new `mf-gate-test*` directory is in `/tmp`.
- The seven `projects/miniforge` gate integration tests that use the fixture, directly or through `judge_fixtures.clj`,
  pass with the project's test directory added to the classpath.
- clj-kondo, cljfmt and stratum-lint are clean on the three files.

## Deployment Plan

None. Test code only.

## Related Issues/PRs

None.

## Checklist

- [x] The new test fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
