<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tui-views): distinguish missing evidence from failed checks

## Overview

API surface class 1. The selected workflow evidence view now tells operators
when validation or policy has not reported a verdict.

## Motivation

Selecting a running OPSV workflow can provide a phase and individual gate
results with no overall verdict. The registered projection reported zero
errors with a failure mark and asserted that policy violations existed.
Neither conclusion follows from missing results.

## Changes in Detail

Separate the shared CI and policy tree constructors from the five-layer
projection namespace. Keep the existing projection entry points. Both
workflow renderers use one evidence builder. Only explicit verdicts report
pass or fail. A failed validation without an error list reports failure
without inventing a count. Individual gate events are not overall verdicts.
Search now indexes the visible evidence projection, not a second list of
guessed labels. An aggregate view cannot match a hidden workflow. Extract
the line matching and workflow field inputs to keep search in three layers.

## Testing Plan

Reproduce the issue through the screen registry and compare both renderers.
Check missing, incomplete, malformed and independent pass and fail results.
Compare check, pack, violation and readiness nodes before and after the
extraction. Preserve aggregate navigation and existing phase labels.
Check that each match identifies the actual label and row, including
the no-workflows row when no workflow is selected.

## Deployment Plan

No new commands, data sources, permissions or effects. No change to the
stored workflow. This corrects evidence presentation, not service discovery,
current deployment observation or the full Fleet drill-down.

## Related Issues/PRs

N5 §3.2.6 and N7 §3.2. Related to [sealed run detail](https://github.com/miniforge-ai/miniforge/pull/3835).

## Checklist

- [x] Reproduce the absent verdicts through the registered projection.
- [x] Confirm parity on 42 prior CI, policy and readiness outputs.
- [ ] Pass both runtimes, hosted CI and both reviews.
