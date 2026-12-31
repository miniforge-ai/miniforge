<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): Keep dependency facts from the failure that ended a run

## Overview

The workflow runner and CLI publish optional dependency facts on
`:workflow/failed`. N3 keeps the failure class independent of attribution.

## Motivation

A CLI summary can show the first error after several attempts. Reading that
summary could blame Claude for a later GitHub outage.

## Changes in Detail

The CLI calls the workflow interface for returned failures. Both use the
failure classifier on the selected diagnostic. For a throw, the CLI uses
the original exception or anomaly. Interruptions carry neither field.

Both event profiles use the classifier interface to keep only the source,
optional vendor, dependency class and retryability. The journal protects
those facts during redaction. Missing or invalid facts leave the class intact.

## Testing Plan

Exercise the spec runner with a retry, a throw and an interruption. Check
both event profiles, malformed fields and replay after reopening the journal.

## Deployment Plan

Merge into main before the rolling health changes. Existing consumers can
ignore the optional field. The manager still evaluates error budgets alone.

## Related Issues/PRs

Base branch is main. No prerequisites. See [#3633](https://github.com/miniforge-ai/miniforge/pull/3633)
and the [dependency taxonomy](../../work/external-dependency-health-and-failure-attribution.spec.edn).

## Checklist

- [x] Check the selected failure and both publication profiles.
- [x] Check the outgoing diff against N1 and N3.
