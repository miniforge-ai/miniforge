<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(self-healing): shell workarounds are suggested, never run

## Overview

Self-healing no longer runs a workaround's shell command on the host. It
returns the command for the operator to run. API surface class: internal.

## Motivation

`self-healing` matches an agent's error to a known workaround. Three bundled
patterns name a shell command: `sudo chown`, `ollama serve` and
`opencode auth login`. The code ran such a command with `/bin/bash -c`.
Issue #2930 lists what was wrong with that:

1. It asked only for commands marked as needing sudo, and ignored
   `:auto-apply false`, which all three patterns say.
2. The OpenCode pattern matches any backend's "not authenticated" message.
3. It waited for the command without a deadline. Two of the three commands do
   not end by themselves.
4. It ran on the host in governed mode too.

Production code does not reach it today. Its callers are the agent
component's `DefaultExecutor` and `wrap-phase-execution`, and neither has a
caller outside tests.

All three patterns also say `:operator-action`. So the command belongs to the
operator, and there is nothing left to run, approve or time out.

## Layer

Application, in the `self-healing` component.

## Changes in Detail

1. `workaround_detector.clj`:
   1. A shell workaround answers as an environment variable one already did:
      not applied, with the command as the `:suggestion`.
   2. The code that ran commands, prompted, and kept approvals in
      `workaround_approvals.edn` is gone.
   3. A suggestion, or a workaround of unknown type, now says
      `:applied? false`. Both said true before, and were counted as failures
      in the workaround registry.
2. A backend switch is applied as before.

### Decisions

1. Removing the execution is the second of the two outcomes the issue
   accepts. Approval, a deadline and a governed-mode check would be new code
   that nothing calls.
2. `detect-and-apply-workaround` still accepts an options map, now ignored.
   The agent's `core.clj` passes an empty one. Editing that file would also
   mean splitting it, because it has five layers and the limit is three.
3. An existing `workaround_approvals.edn` is left where it is. Nothing reads
   it.

## Testing Plan

1. Each bundled shell command is returned as a suggestion, not applied.
2. A pattern that asks to be applied, with a command that would create a
   file, creates none.
3. The existing detector, registry and state-file tests pass.

## Deployment Plan

Merge to main. No production path changes.

## Related Issues/PRs

1. #2930: the issue this fixes.
2. #2923: the review that found it.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
