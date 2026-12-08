<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: load the UI rules when UI files change

## Overview

The shared standards now carry a UI restraint rule (dewey 060) and a web
console section in `design/ux-miniforge.md`. Nothing put either in front of
an agent editing this repo's UI. This PR bumps the standards submodule to
the commit that adds them. It adds a path-scoped `.claude/rules/ui.md` that
Claude Code loads when a view, style, script or message catalog is touched,
and it regenerates the policy pack.

## Motivation

The `design/*.md` guides were never injected into agent prompts, and the
pinned standards predate dewey 060. An agent changing the web dashboard
or the TUI saw neither rule.

## Changes

| File | Change |
|------|--------|
| `standards/miniforge` | `72f451d` → `95f7116`: adds dewey 060 and the web console section (#152), plus the Ruby rules 280 and 281 (#149) |
| `.claude/rules/ui.md` | New. Its `paths` cover CSS, HTML, JS, ClojureScript, the web dashboard and TUI views, and `messages/*.edn`. It points to dewey 060 and the web console section and summarizes them as a checklist. |
| `components/phase/resources/packs/miniforge-standards.pack.edn` | Regenerated with `bb standards:pack`. It gains `:std/ui-restraint`, `:std/ruby-rails`, `:std/ruby-stratified-files` and `:std/pr-merge-gate`. |
| `agents.md` | The PR Merge Gate section said the pinned standards lack `workflows/pr-merge-gate.mdc`. After this bump they include it, so the section now points to that file and keeps its summary. The quick-reference table gains a row for UI changes. |

## Testing

- `bb standards:pack` compiled every rule with no failures.
- `bb pre-commit` ran on each commit.
- The pack entries were checked by id. The merge-gate summary in
  `agents.md` was compared with the shared rule; it is a subset with no
  conflicting statement.
