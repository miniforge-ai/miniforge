<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: `bb qualify` runs a gate; report files publish through temp files

## Overview

`bb qualify <gate-namespace/gate-name>` looks the gate up in
`resources/qualification/gates.edn` and runs its scenario namespace's `-main`
in a fresh JVM from the repository root, passing on the gate's exit code. The
report writer now writes each file in full to a temp file and hard-links it
into place, so a crash never leaves a partial report under a report's name.

## Motivation

Gate evidence needs one repeatable command per gate, and the report must name
the build of this checkout. A task started from a git hook inherits variables
such as `GIT_DIR` that bind git to another repository; the test launchers
already strip them, and the gate launcher must too. The schema and runner PRs
promised crash-safe report files once the command-line entry point existed.

## Changes in Detail

1. `bb-qualify` component (Babashka):
   1. `launch-plan`: one qualified gate id (a leading `:` allowed) found in
      the registry gives `clojure -M<aliases> -m <ns> bb qualify <gate>`, so
      the scenario receives the repeat command to record. The environment
      loses git's repository-binding variables through
      `bb-test-runner/sanitize-git-worktree-env`, the list the test launchers
      use.
   2. Not exactly one argument, an unqualified id, an unknown gate or a
      malformed entry is an anomaly; its message lists the known gates.
   3. `run!` prints that message and returns 2, or launches the gate with
      inherited stdio and returns its exit code.
   4. Messages come from `config/bb-qualify/messages/en-US.edn`.
2. `resources/qualification/gates.edn`: the registry, empty until the first
   gate scenario lands; its header documents an entry and the `-main`
   contract.
3. `bb.edn`: the `qualify` task. `projects/bb-utils`, `workspace.edn` and the
   root `deps.edn` include the component.
4. `qualification/writer`: both bodies are written to synced, hidden temp
   files in the gate directory, then hard-linked into place, JSON first and
   then EDN, with the directory and its ancestors synced after each link
   (`file-durability/sync-ancestry!`), so a power loss cannot keep the EDN's
   name and lose the JSON's. A link replaces nothing. On any failure,
   including a sync's anomaly (returned as the write failure), the files this
   call linked are removed newest first, with a directory sync after each
   removal, stopping if a sync fails. Temp files are always discarded with
   `File.delete`, which reports a failed delete instead of throwing, so a
   temp file that cannot be removed stays and does not turn a published
   pair into a write failure. A crash,
   or a failed write whose rollback sync also fails, can leave a temp file or
   a JSON without its EDN, never a partial report or an EDN without its JSON;
   the EDN is the record. A file system without hard links fails the write.

## Testing Plan

1. `bb-qualify` interface tests: a registered gate, with or without a leading
   colon, launches its `-main` with the repeat command and without
   `GIT_DIR`/`GIT_INDEX_FILE` (other variables kept); no argument, two, an
   unqualified id, an unknown gate and a malformed entry are anomalies of the
   right type; an unknown gate exits 2 without launching. `run!` on a
   registered gate, with `proc/sh` stubbed, launches once with the gate's
   argv, the root as `:dir`, the sanitized environment and inherited
   streams, and returns the child's exit code, 0 or 3.
2. Writer tests: a temp write that fails leaves no file; publishing onto an
   existing file throws and keeps it; an existing JSON or EDN fails the run,
   keeps the existing file, and leaves nothing else; a directory sync that
   fails after either link returns its anomaly and leaves no report file,
   and when the rollback's own sync fails only the JSON stays; a rollback
   that throws still removes both temp files; a successful write leaves
   exactly the two report files; temp files that cannot be removed after
   both links (directory made read-only) leave the write successful, both
   reports in place and the two temp files beside them. Without the fix
   that test fails with `AccessDeniedException`.
3. Mutation checks: removing the environment stripping, the one-argument
   check, the JSON rollback, the temp-file deletion, the failed-write
   cleanup, the directory sync, or newest-first rollback each fails a test,
   as does launching without the environment, from another directory, or
   without returning the child's exit code.
4. By hand: `bb qualify` with no argument, an unknown gate and two arguments
   prints the usage or unknown-gate message and exits 2; a probe registry
   entry launches a JVM, and its exit code 1 comes back.

## Deployment Plan

None. The first gate scenario (#2422) adds the first registry entry.

## Related Issues/PRs

Follows the qualification schema (#2472) and runner (#2474) PRs. Shared
harness for tracker #2421.

## Checklist

- [x] The gate's build is this checkout's, whatever a git hook exported.
- [x] No partial report file under a report's name after a crash.
- [x] The repeat command reaches the scenario to record.
