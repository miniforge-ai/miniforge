<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: drop a former design partner's ticket keys and names

## Overview

Four PR docs carried a former design partner's issue-tracker keys in
their filenames, and one more cited a key in its text. A codex test
fixture named one of the partner's internal services, and a PR doc
named the partner. This change removes all of them.

## Motivation

Earlier changes in this series removed the partner's name and its
internal tool names. The ticket keys and the service name identify the
partner just as well. Git history still contains the old text; this
change does not rewrite history.

## Changes

| File | Change |
|------|--------|
| `docs/pull-requests/2026-12-08-fix-native-harness-tls.md`, `…-fix-private-kubernetes-tls.md`, `…-fix-runtime-tolerations.md`, `…-fix-kubernetes-scale-from-zero.md` | Renamed to drop the ticket key. Content unchanged |
| `docs/pull-requests/2026-12-14-claude-miniforge-ux-review-6rhttj-doc-headers.md` | Lists two of the renamed files by their new names |
| `docs/pull-requests/2026-12-10-ci-auto-stable-tag.md` | Calls the standards change "the Python strata rule" and keeps its PR link |
| `docs/pull-requests/2026-12-16-codex-2510-workload-placement.md` | Says "design-partner execution" |
| `components/codex/test-resources/codex-fixture/nodes/scars/vpc-ip-exhaustion-under-scale-test.md` | Says "A scale-up test" |

No code or test reads the renamed docs or the fixture's prose.

## Testing

- `git grep` on this branch finds no ticket key of the form `PLATFORM-<n>` and none of
  the partner's names.
- `bb pre-commit` passes.

## Related

- `2026-12-08-chore-drop-partner-tool-name.md`: the previous change in
  this series.
- The partner's names in git history are tracked separately.
