<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-software-factory): a governed run loads files in scope from the capsule's checkout

## Overview

A step of the governed-mode fix (N11 §6.1), stacked on #3275 (`feat/governed-phases-capsule-checkout`). With
that PR a governed run's verify, review and policy-pack gates read implement's files from the capsule's
checkout, and the guard (`governed-host-reads`) refuses explore and implement, which still read the host.

This PR:

1. Makes a governed explore load the input's `:files-in-scope` from the capsule's checkout, confined to it,
   instead of the host worktree, an input `:worktree-path`, or the process's working directory.
2. Makes a governed implement load its existing files the same way. Before, it ran `cat <workdir>/<path>` in the
   capsule with no confinement and no limits, and took the context pack's files, read from the host worktree,
   first.
3. Lets a governed run run explore.

Implement stays refused: its context pack and repo map, its session checkpoint, its curator and two of its
default gates still read the host worktree (Known Limits 1). A local run is unchanged.

## Motivation

The Known Limits 10 of #3265 lists the phases and gates that read the host worktree in a governed run. Its
item 1 is explore: the input's `:files-in-scope` were read from the host with no check for `..` or links, so
input could name any host file the process can read, and the agent would get it. This PR fixes item 1 and the
files-in-scope part of item 2.

## Changes in Detail

1. `phase/file-context`:
   1. `load-files-with`: `load-files-in-scope`'s limits (`:max-files`, `:max-lines-per-file`) and result shape,
      each path read with a function the caller passes. A path it returns nil for is left out.
   2. `limited-entry` builds one file map from text; `host-file-text` reads a host file through #3270's
      `file-within-root`, nil for a missing path, a directory, a read failure, or a path whose real path leaves
      the worktree. Both come out of the old `read-file-limited`, which had no other caller outside its test.
   3. `load-files-in-scope` is `load-files-with` over `host-file-text`, with the same results as before.
   4. The phase interface exposes `load-files-with`.
2. `capsule-checkout/load-files-in-scope`: `load-files-with` over `read-file`, the confined capsule read of #3275
   (`gate/capsule-file-text`): a path that is absolute, names `..`, has a line break, or resolves outside the
   checkout or to anything but a regular file runs nothing or reads nothing.
3. Explore (`enter-explore`): for a governed run (`capsule-target`) it loads from the capsule's checkout with
   its configured limits; otherwise it reads the host as before.
4. Implement (`implement-context/resolve-existing-files`): after the cached files, a governed run loads from the
   capsule's checkout with the default limits and never takes the context pack's files; a host run takes the
   pack's, else the host files, as before. `load-files-from-capsule` and its tests are removed.
5. The guard: `capsule-safe-phases` adds `:explore` with its trace; explore has no agent and no gates. Its tests
   move `:explore` from the refused lists.

## Behavior Changes

Each applies to a governed run only.

1. The guard allows explore, which #3265 refused. A governed run of a shipped workflow still stops at
   implement.
2. Explore's and implement's files in scope come from the capsule's checkout, which the agent edits, not the
   host worktree. An input `:worktree-path` is not read.
3. A file in scope that does not resolve to a regular file inside the checkout is left out, as the host loader
   leaves out a missing one: a link out of the checkout, `..`, an absolute path. Implement now applies the host
   loader's limits there too (25 files, 500 lines each).

## Known Limits

1. Implement stays refused. It still indexes the host worktree for its context pack and repo map
   (`implement-context/build-context-pack`), reads and writes its session checkpoint there, and its curator
   falls back to a snapshot of the host worktree. Its default gates `:format` (tool configs read from the host's
   `.miniforge/tools`) and `:stale-references` (git in the host worktree) stay refused. The next PRs move these.
   Its first entry also caches the files it loaded (`:execution/cached-files`), and every later entry, a redirect
   from verify or review included, reuses them; this predates the PR.
2. A path left out is left out silently, as on the host. A path naming a file outside the checkout reads as
   missing, not as a refusal: a file in scope may be one implement is about to create.
3. A process the agent left running (#3265 Known Limits 7) can swap a link between `realpath` and `cat` (#3275
   Known Limits 4).
4. Not validated on a real runtime: the tests run the capsule as a local shell in a temporary directory.

## Testing Plan

### New and changed tests

1. `phase-software-factory.capsule-checkout-test`, with a host worktree holding `src/a.clj` "base" and a capsule
   checkout holding `src/a.clj` "edited", `src/new.clj` "created" and a link to the host's file:
   1. `load-files-in-scope` returns the capsule's files and leaves out a missing file, the link out, a `..` path
      and an absolute one; `:max-files` bounds the paths read (one command run for one file) and
      `:max-lines-per-file` cuts a file, marked `:truncated?`.
   2. A governed explore and a governed implement (`resolve-existing-files`, given a context pack with its own
      `src/a.clj`) both get the capsule's "edited" file and nothing through the link, though the input names the
      host worktree as `:worktree-path`. Given 30 paths, explore reads the 2 its `:phase-config` allows and
      implement the default 25. A host run of the same context gets the host's "base" in explore and the pack's
      file in implement.
2. `implement-test`: the tests of the removed `load-files-from-capsule` are removed.
3. `workflow.governed-host-reads-test` and `governed-guard-registry-test`: explore leaves the refused lists.

### Counts

Items 1 and 2 ran under babashka, item 3 on the JVM; CI runs the bricks on the JVM.

1. The namespaces the changes touch (`capsule-checkout-test`, `explore-test`, `implement-test`, and #3275's
   `review-artifact-resolution-test`, `review-reviewer-failure-test`, `verify-test`, `policy-pack-test`,
   `governed-host-reads-test`): 137 tests, 527 assertions, 0 failures.
2. 10 mutants, all killed:
   1. Explore or implement reading the host in a governed run.
   2. Explore dropping its configured limits, or implement raising the default.
   3. Implement taking the pack's files when there are some.
   4. The capsule loader reading the checkout directory on the host, which follows the link out.
   5. `load-files-with` ignoring `:max-files`, not truncating, or keeping a path it could not read.
   6. On the JVM, the guard without `:explore` (`every-registered-phase-is-reviewed-test` fails).
3. On the JVM, those namespaces plus `governed-guard-registry-test` and `plan-test`: 182 tests, 705 assertions,
   0 failures.
4. After merging #3275 (with main and #3270):
   1. #3270's `file-context-test/reads-stay-in-the-worktree-test` calls `host-file-text` where it called
      `read-file-limited`, comparing the file's raw text, with every case kept. A mutant reading without
      `file-within-root` fails 4 of its assertions.
   2. Under babashka, item 1's namespaces: 139 tests, 533 assertions, 0 failures.
   3. On the JVM, every `release*-test` of phase-software-factory, `capsule-checkout-test`, every gate test
      namespace, `file-context-test`, `explore-test`, `implement-test`, `review-artifact-resolution-test`,
      `verify-test`, `governed-host-reads-test` and `governed-guard-registry-test`, 45 namespaces: 562 tests,
      2451 assertions, 0 failures.

## Size

`bb pr-budget`: 270/600, against #3275's head.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: runs a governed run's agent CLI in its capsule; this fixes item 1 of its Known Limits 10, and the
   files-in-scope part of item 2.
2. #3275: verify, review and the policy-pack gates read the capsule's checkout; this reuses its confined read.
3. Next: implement's context pack, session checkpoint and curator read the capsule; then the stale-references
   and format gates run there, and the guard allows implement.

## Checklist

1. [x] Each capsule read goes through the executor's own execute function; no branch on runtime kind.
2. [x] Explore and implement share one loader for the host and the capsule (`load-files-with`).
3. [x] Tests ship with the code; each new check has a mutant (Counts 2).
4. [x] Explore's trace is in `governed-host-reads`.
