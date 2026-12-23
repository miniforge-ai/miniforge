<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): check bounded design alternatives on implementation retries

## Overview

Give a retried catalog worker one trusted planning instruction to check
whether a smaller design meets the original criteria. Preserve the option
to stop when a required guarantee is unavailable.

## Motivation

The [event batching pilot](https://github.com/miniforge-ai/miniforge/actions/runs/50557099665)
reproduced the idle flush gap. A [retry](https://github.com/miniforge-ai/miniforge/actions/runs/50558567282)
again concluded that a permanent scheduler required a new shared shutdown owner.
A separate offline JDK probe demonstrated a one-shot deadline with an atomic
claim. It ignored a stale callback and left no pending work. That illustrates
a design worth testing. It provides no evidence of a production improvement.

## Changes in detail

- Accept optional retry guidance in the trusted CLI template.
- Add it once before the untrusted evidence when a record has retry history.
  Keep prior worker output out of the instructions.
- Preserve the original candidate, baseline, constraints, experiment, scope,
  attempt identity, publication checks and review requirements.
- Keep first attempts and templates without guidance unchanged.

## Testing plan

Run the catalog plan, retry, execution, publication and job tests.
Check empty and repeated history, the absence of prior error text in the
description, unchanged acceptance criteria and compatibility with old templates.

## Deployment plan

After review and CI, replay the same unpublished attempt on its frozen baseline.
Only a signed, reviewed and measured merge can establish adoption. Leave recurring
implementation off until verification. Removing the optional field restores the
original description on retries.

## Related work

Follows the catalog planning and assessment fixes in #2674 and #3143.

## Checklist

- [x] Localized to the CLI catalog planning layer
- [x] Regression tests included
- [x] No changes to scheduling, permissions, selection or verification gates
