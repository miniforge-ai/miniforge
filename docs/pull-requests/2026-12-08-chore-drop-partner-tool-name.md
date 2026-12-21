<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: stop naming a former design partner's internal tool

## Overview

Seven files named an internal tool of the organization whose data was
used during a possible design-partner beta. The codex test fixture now
calls its scar `fail-open-enablement-leak`. Two PR docs now cite the
"production-readiness review", the name another PR doc already uses. Two
work specs drop the sentences that pointed at the tool.

## Motivation

The earlier change in this series removed the organization's name. Its
internal tool names identify it just as well, so they go too. Git
history still contains the old text; this change does not rewrite
history.

## Changes

| File | Change |
|------|--------|
| `components/codex/test-resources/codex-fixture/nodes/scars/fail-open-enablement-leak.md` | Renamed from the tool-named file; `id` follows the new name |
| `components/codex/test-resources/codex-fixture/nodes/problems/fail-closed-by-default.md` | `scars` entry and wiki link use the new id |
| `components/codex/test/ai/miniforge/codex/interface_test.clj` | `escalations-are-flagged` expects the new id |
| `docs/pull-requests/2026-11-01-fix-release-skip-probe-committed.md`, `docs/pull-requests/2026-11-05-fix-cancel-interrupts-phase.md` | Cite the production-readiness review |
| `work/pr-comment-monitoring.spec.edn` | Drops the note that credited the tool |
| `work/tui-decomposition-workflow.spec.edn` | Drops the two references to the tool's decomposition pattern |

The codex loader keys nodes by their frontmatter `id`, so the rename
changes only the fixture's id and the test that asserts it.

## Testing

- `ai.miniforge.codex.interface-test`: 10 tests, 28 assertions, 0
  failures.
- Both work specs still parse as EDN.
- `git grep -i` for the tool name returns no files.
