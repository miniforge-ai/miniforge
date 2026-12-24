<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): a governed format check loads no tools of the host worktree, and the guard allows implement

## Overview

A step of the governed-mode fix (N11 §6.1), stacked on #3280 (`feat/governed-stale-references-capsule`). The
`:format` gate, a default gate of implement, builds its tool registry from the host worktree's `.miniforge/tools`.
Those tool configs come from the task repo, and they name the LSP commands the gate's repair would start on the
host. In a governed run the host worktree also holds the base, not the checkout the agent edits. So the guard
refuses the gate, and with it every implement that keeps the phase type's default gates.

This PR:

1. Makes a governed format check load only the built-in and operator tools, none of the host worktree's.
2. Makes a governed repair format nothing and start no LSP.
3. Lets a governed run carry `:format`, and run implement, each with its trace in the guard.

A local run is unchanged. Release stays refused, so a governed run still stops before it.

## Layer

Domain: one gate's tool loading, and the guard's lists. Depends on #3280 (open).

## Motivation

The Known Limits 10 of #3265 lists the phases and gates that read the host worktree. This PR fixes its item 8,
the format gate. With #3276 and #3279 (item 2, implement's own reads) and #3280 (item 7), it is the last of
implement's: implement can now run in a governed run.

## Changes in Detail

1. `gate.format.tools`:
   1. New `project-dir`: the directory whose `.miniforge/tools` the registry loads. The run's worktree (or `.`)
      as before; nil for a governed run, identified, as the other capsule gates identify it, by an execute
      function in the context.
   2. `create-registry` takes the context and passes `project-dir` to `tool-registry/create-registry`.
      `get-or-create-tool-registry` and `registry-context` pass the context. The stratum autofix moves the two
      up one layer.
2. `gate.format/repair-format`: a governed run returns success with nothing formatted, before it builds a
   registry. A local repair is the same code as before, one level deeper. The namespace docstring names the tool
   sources.
3. `governed-host-reads`:
   1. `capsule-safe-gates` adds `:format`: the artifact's paths, matched against the built-in and operator LSP
      tools; a governed repair formats nothing and starts no LSP. The list's docstring now admits a gate that
      reads only the operator's files on the host.
   2. `capsule-safe-phases` adds `:implement`, with the trace below.
4. Tests:
   1. `gate.format-test`: a worktree whose `.miniforge/tools` declares a format-capable LSP for `*.zz` files.
      A local check lists `src/a.zz` and `src/b.clj`; a governed check lists only `src/b.clj`, which the built-in
      Clojure tool formats. A governed repair builds no registry, starts no LSP, leaves the host file as it was
      and reports nothing formatted.
   2. `governed-host-reads-test` and `governed-guard-registry-test`: implement and `:format` leave the refused
      lists. The refused examples are now release and `:behavioral`; implement with its phase type's default
      gates is allowed; the workflow with no verify phase runs plan and implement and stops at release.

## The implement trace

What the implement phase reads, in a governed run, and where:

1. Files in scope: from the capsule's checkout, confined to it (`capsule-checkout/load-files-in-scope`, #3276),
   through `implement-context/resolve-existing-files`. A retry reuses them from `:execution/cached-files`.
2. Context pack: none. `implement-context/resolve-pack-context` builds no pack of the host worktree (#3279).
3. The implementer: an artifact session in the capsule (#3265). Its pre-session snapshot is taken through the
   executor (`file-artifacts/snapshot-via-executor`). It neither reads nor writes the host session checkpoint
   (#3279).
4. The curator: collects files through the executor only (`curator.evidence/capsule-collection?`, #3279), from
   the capsule workdir. Nothing in production sets `:execution/pre-session-snapshot`.
5. Task base refs: data from the context (`implement-context/base-ref-candidates`); no git runs.
6. The task's other inputs: the knowledge store, peer messages, the Codex pin, and the guidance addendum
   (`phase/load-guidance-addendum`), as plan's task holds them. The addendum's packs come from the operator's
   home and from `.miniforge/packs` in the process's working directory, not from the run's worktree.
7. `leave-implement`: post-processes the result. Beyond it, it reads the operator's Codex and writes the run's
   checkpoint ledger and the knowledge store (`gap-wiring/record-phase-misses!`,
   `knowledge/capture-repair-learning!`), none of them in the host worktree.
8. Its default gates: `:syntax`, `:lint`, `:no-secrets`, `:codex-consultation` (already allowed),
   `:stale-references` (#3280) and `:format` (this PR).

After the phase, the runner's boundary persist commits in the capsule (`:execution/capsule-workdir`), as for every
phase.

## Behavior Changes

1. A governed run's implement phase runs, with its default gates. Before, the guard refused it.
2. A governed format check lists only the files a built-in or operator LSP tool formats. A tool the task repo
   declares in `.miniforge/tools` no longer counts. The check passes either way: formatting is repair.
3. A governed format repair formats nothing. It had no production caller (`gate/repair-gate` is its only entry).

## Known Limits

1. A governed run still stops at release: the guard refuses it (#3265's Known Limits 10, item 5, waits on
   #3275 and the release credential decision).
2. A governed check reads the operator's `~/.miniforge/tools` on the host, as a local check does. Those are the
   operator's configs, not the task repo's.
3. Not validated on a real runtime: the tests run implement's reads with stubs and local shells.

## Testing Plan

### Checks

1. Under babashka, `gate.format-test`, `gate.interface-test` and `workflow.governed-host-reads-test`: 42 tests;
   the only failures are the 4 repair tests that fail on main as well (they need the JVM's file APIs).
2. 5 mutants, all killed: the governed check loading the host worktree's tools; the governed check loading no
   tools at all; the governed repair running; the guard without `:implement`; the guard without `:format`.
3. On the JVM, every `release*-test` of phase-software-factory, `capsule-checkout-test`, every gate test
   namespace, `file-context-test`, `explore-test`, `implement-test`, `implement-retry-integration-test`,
   `review-artifact-resolution-test`, `verify-test`, the two guard tests, `curator-test` and `implementer-test`,
   48 namespaces: 615 tests, 2822 assertions, 0 failures.
4. On the JVM, the workflow tests that run phases through the guard (`gate-denied-persist-test`,
   `runner-environment-persist-test`, `runner-extended-test`, `dag-activation-diagnostics-test`,
   `runner-vocabulary-test`): 74 tests, 162 assertions, 0 failures. `gate-denied-persist-test`'s refused phase
   is the test phase `:runner-test-implement`, which stays refused.

## Size

`bb pr-budget`: 156 / 600 against `feat/governed-stale-references-capsule`.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: runs a governed run's agent CLI in its capsule; this fixes item 8 of its Known Limits 10.
2. #3276, #3279, #3280: implement's own reads, and its stale-references gate.
3. #3281: split the format gate within the layer budget, so it could be changed.

## Checklist

1. [x] No governed path reads the host worktree's tool configs or starts an LSP on the host.
2. [x] A local run is unchanged.
3. [x] Tests ship with the code; each new check has a mutant (Checks 2).
