<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(cli): remove the four unused `ai.miniforge.cli.tui` namespaces

## Overview

`ai.miniforge.cli.tui` and its three sub-namespaces (`terminal`, `risk`,
`interaction`) have no caller. `mf tui` runs the tui-views component
instead. This PR deletes them under no-dead-code (008) and points one
informative spec at tui-views.

## Motivation

1. No code reaches the four namespaces at runtime. The search covered:
   1. Every source, test, task and config file outside `docs/`, `specs/`
      and `work/`, for `cli.tui`, `cli/tui` and `cli_tui`. The only matches
      were the four files themselves.
   2. `bb.edn` and `tasks/`: no task names them.
   3. String-built requires (`requiring-resolve`, `optional-provider`,
      `optional-composition-var`): those in `bases/cli` name the
      tui-views, evidence-bundle and phase-opsv interfaces, and none names
      a `cli.tui` namespace.
   4. `projects/miniforge-tui`: its entry point is `ai.miniforge.cli.main`.
      Its build compiles every source directory ahead of time, so the four
      namespaces were compiled into the artifact but never loaded.
   5. EDN registries: none names them.
2. The rule-210 split of `tui.clj` (#1821, doc
   `2026-08-19-refactor-split-cli-tui.md`) already recorded zero external
   callers.
3. `interaction/read-key` and `terminal/get-terminal-size` held four of
   the five `babashka.process` calls in the repository that pass options
   after the command (see the scan below). Deleting the code removes them.

## Changes in Detail

1. Deleted, 625 lines in all:
   1. `bases/cli/src/ai/miniforge/cli/tui.clj`: `render-box`,
      `render-tree-item`, `render-pr-detail` and `render-two-pane`.
   2. `tui/terminal.clj`: ANSI color tables, cursor and screen escapes,
      `get-terminal-size` (`stty size`), `truncate`, `style` and
      `pad-right`.
   3. `tui/risk.clj`: `risk-colors`, `risk-icons` and `analyze-pr-risk`.
   4. `tui/interaction.clj`: navigation state, key mapping, `read-key`
      (`stty raw`), and `gh` fetches of PRs and PR details.
2. What replaced them. `mf tui` goes `main/tui-cmd` →
   `commands.monitoring/tui-cmd` →
   `ai.miniforge.tui-views.interface/start-standalone-tui!`. In that path:
   1. Boxes, trees and two-pane layout: tui-engine's `layout.container`
      (`box`, `split-h`, `split-v`) and `widget.tree`.
   2. The PR detail pane: tui-views' `views/pr-detail`.
   3. Terminal setup, size and colors: tui-engine's Lanterna screen and
      `style`.
   4. Keys and navigation: tui-engine's `input` (`poll-key`,
      `normalize-key`) and the tui-views model.
   5. PR lists: tui-views reads them through pr-sync.
   6. PR risk: tui-views' `fleet-risk-triage` and `pr-fleet`'s
      `risk-indicator`, plus pr-train's `risk` namespace, which scores
      configured factors.
3. Not carried over. `risk/analyze-pr-risk` classified a PR by keywords
   in its title (bump, deps, docs, fix, refactor, feat) and by size. It
   also returned `:complexity` (trivial to complex) and a
   `:suggested-action` string. Nothing in tui-views or pr-train uses title
   keywords, and neither has those two fields. Removing them is a choice
   made here: they had no caller, and pr-train's factors cover size.
4. `specs/informative/tool-registry.md`: the open item "TUI panel in
   `cli/tui.clj`" now names `components/tui-views`, so it does not direct
   work to a deleted file.
5. Not changed: `docs/standards/strata-violations-baseline.md`, the
   2026-08-19 split doc, `work/stratum-lint-baseline-2026-07-24.findings.txt`
   and the deprecated and archived specs. They record past states.

## Scan for options after the command

babashka.process 0.5.22 reads options only from a leading map, or from
a trailing map when the call has exactly two arguments. A keyword or map
anywhere else becomes a command argument. For example,
`(process/sh "gh" "pr" "diff" n :dir wt)` runs `gh pr diff n :dir wt` in
the JVM's working directory.

A rewrite-clj scan of every `.clj`, `.cljc`, `.bb` and `.edn` file outside
`.git`, `node_modules`, `target` and `.worktrees` checked each call to
`sh`, `shell`, `process`, `exec`, `pipeline` and `pb` through a
`babashka.process` alias or refer. On main at 5cf9211d5 it read 161 files
and found 5 calls:

1. `cli/tui/interaction.clj`, three `stty` calls with `:in` after the
   command. Deleted here.
2. `cli/tui/terminal.clj`, `stty size` with `:in` after the command.
   Deleted here.
3. `pr-lifecycle/responder_fix.clj`, `gh pr diff` with `:dir` after the
   command. Fixed in its own PR (fix/responder-diff-in-worktree).

No other live code has the fault, so the scan needs no further PR.
`bb.edn` and `tasks/` task `shell` calls were checked separately; they
pass options first.

## Testing Plan

1. clj-kondo over `bases/cli/src` and `bases/cli/test`: 0 errors and 2
   warnings, both in test files this PR does not touch and both on main.
2. Repository-wide search after the deletion: no file outside `docs/`,
   `specs/` and `work/` names the four namespaces.
3. Nothing loads these namespaces, so no test exercised them and none is
   removed.
4. With main 4cd53933f7 merged in, through the shared JVM lock: every
   namespace under `bases/cli/src` loads, 167 namespaces and 0 failures.

## Deployment Plan

No migration. The `miniforge-tui` artifact no longer contains the four
compiled namespaces. No entry point or command changes.

## Related Issues/PRs

1. #1821 split `tui.clj` under rule 210 and recorded zero callers.
2. The fetch-pr-diff fix (fix/responder-diff-in-worktree) fixes the one
   live finding of the scan.

## Checklist

1. No code, task, script or registry references the deleted namespaces.
2. The replacing code path, and the behavior not carried over, are
   named above.
3. The scan's findings are listed, and the live one has its own PR.
4. The informative spec points at the live component.
