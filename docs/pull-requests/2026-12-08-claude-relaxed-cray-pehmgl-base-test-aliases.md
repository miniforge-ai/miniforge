<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(bases): poly runs the cli, lsp-mcp-bridge and mcp-context-server tests

## Overview

Polylith adds a brick's `test` directory to a project's test classpath
only when the brick's own `deps.edn` declares
`:aliases {:test {:extra-paths ["test"]}}`. `bases/cli`,
`bases/lsp-mcp-bridge` and `bases/mcp-context-server` had no such alias,
so `poly test :all` (CI's `bb test:poly` on main) never ran their tests.
This PR adds the alias to each base and fixes the tests that fail once
they run.

## Motivation

The three bases carry tests that CI has not run. Run from the workspace
root, some of them fail on main:

- `cli.config-schema-source-scan-test/schema-covers-every-user-config-access-in-src-test`
  reports 9 paths missing from the user-config schema. None is a user
  config read.
- `lsp-mcp-bridge.mcp.server-test` starts the bridge with a hand-built
  `bb -cp` that lacks the bridge's Maven deps, so the bridge exits on
  `Could not locate slingshot/slingshot.bb` before it answers.
- `cli.workflow-runner.resume-records-test/a-live-target-test` failed on
  a real bug, fixed by #2683.

Running the bases' tests also breaks two suites that were passing:

- `event-stream.sinks-test` and `event-stream.retention-hold-test`: a
  project runs every brick's tests in one JVM, and cli's tests (run
  before event-stream's) load `workflow.checkpoint-store-gc`, whose
  `::checkpoint` retention hold keeps an archive whose events it cannot
  read. The cleanup tests' `"{}"` event files are such archives, so
  cleanup prunes nothing.
- `mcp-context-server.context-confinement-test`: `context_grep` falls
  back to ripgrep, which the CI runner image does not ship; with no `rg`
  every search answers "No matches found."

## Changes in Detail

- `bases/{cli,lsp-mcp-bridge,mcp-context-server}/deps.edn`: a `:test`
  alias of the same shape as the components'.
- `cli/config_schema_source_scan_test.clj`:
  - `not-user-config` names three more files whose `get-in` is on another
    map: `cli/catalog/factory.clj` and `cli/catalog/state.clj` read the
    catalog config (`config/cli/catalog.edn`: `[:template :source-branch]`,
    `[:paths]`, `[:paths :ledger]`), and
    `phase_software_factory/release_publish.clj` reads the release phase
    config (`[:worktree-path]`).
  - `context-sections` removes `:execution` from the roots that count on
    any expression. The workflow context keeps the run's execution state
    under `:execution` (phases completed, review history, status), so a
    path there counts only on a `user-config-expression`. This clears
    `[:execution :phases-completed]`, `[:execution :review-blocking-counts]`,
    `[:execution :review-fingerprints]`,
    `[:execution :review-warning-only-cycles]` and `[:execution :status]`.
    The schema is unchanged.
- `lsp_mcp_bridge/mcp/server_test.clj`: both tests start the bridge with
  `bb lsp-mcp-bridge`, the bb.edn task that carries its classpath and
  deps and that `bb check:bb-classpaths` already keeps loading.
- `workspace.edn`: `miniforge-core` excludes `cli` from its tests, as
  `deliberation-lab` excludes `llm`. In that project:
  - `cli.workflow-runner.context-test` cannot load: it requires
    `phase-software-factory`, which core does not contain.
  - `cli.home-agreement-test` fails: core's app profile names
    `~/.miniforge-core`, while the components resolve `~/.miniforge`.

  `miniforge` and `miniforge-tui` test cli; core still tests the other
  two bases.
- `scripts/test-since-stable.bb`: the three bases leave
  `known-untested-bricks`. `bb test` fails while a listed brick is
  tested.
- `event-stream/test/.../test_helpers/retention_holds.clj`: new
  `without-registered-holds` fixture runs a test with only the default
  retention hold and restores the registered ones after.
  `sinks-test` and `retention-hold-test` use it, so their cleanup results
  no longer depend on which namespaces the JVM loaded first.
- `bb.edn`: `install:ripgrep:apt` installs ripgrep with apt.
  `.github/workflows/ci.yml`'s Test job runs it before the tests.

## Known limit

`home-agreement-test` describes a real split in the core product: its
CLI reads and writes `~/.miniforge-core`, and the components it calls
(`config/miniforge-home`, the event-stream default events directory,
the checkpoint root) use `~/.miniforge`. Fixing it means giving the
components the app profile's home, which is outside this PR.

## Testing Plan

- `clojure -M:poly test :all brick:cli:lsp-mcp-bridge:mcp-context-server`
  runs the three bases in `miniforge` and `miniforge-tui`, and the two
  MCP bases in `miniforge-core`.
- Each fixed test fails on main and passes here.
- With `workflow.checkpoint-store-gc` required first, `sinks-test` and
  `retention-hold-test` fail 7 assertions without the fixture (as in CI)
  and pass with it; the registered holds are the same before and after.
- With `clojure.java.shell/sh` throwing "Cannot run program \"rg\"",
  `context-confinement-test` fails the same 5 assertions as CI; with `rg`
  on the path it passes.
- `installer-integrity-test` passes in CI. In this session's sandbox its
  symlink test fails: the sandbox's `tar` wrapper keeps an archive's
  links inside its folder.
- `bb pre-commit` on each commit; `bb pr-budget` on the branch.

## Deployment Plan

Test and CI only. Main's CI `bb test:poly` runs these suites from the
next push, adding the cli suite's run time once per project that
contains it.

## Related Issues/PRs

- #2683: the checkpoint-announcement fix `a-live-target-test` needed.

## Checklist

- [x] Fixed tests fail on main, pass here
- [x] Schema unchanged
- [x] `bb pre-commit`
- [ ] CI green
- [ ] Copilot review addressed
