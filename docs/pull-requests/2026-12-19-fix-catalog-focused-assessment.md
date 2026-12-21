<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): inspect connected implementation evidence for deferred candidates

## Overview

Allow a manual catalog refresh to follow connected code for one undecided idea.
Keep the existing evidence requirements and the same ranking pass for the batch.

## Motivation

The last assessment saw the repair phase forwarding failures. It missed both
the lint producer and the renderer that supplies feedback to the implementer.
That left the assessor unable to tell which details reach the repair prompt.
A cached branch lookup could also assess an older target than the workflow ran on.

## Changes in detail

- Pin hosted assessment to the workflow commit and retain the public repository check.
- Map product terms to named definitions for lint feedback and repository maps.
  Include arrow names and check each requested definition in the supplied excerpt.
- Reserve one of 16 positions for an optional inspection focus. Reject missing
  or decided keys. Keep the original lexical alternatives alongside the related
  code within the six shared files. A focused run can use all six slots.
- Record the focus and missing definitions. Withhold recommendations when
  evidence is incomplete. No card receives a ranking preference.

## Testing plan

- Run the Python discovery suite, including stale definitions, unchanged deferrals,
  selection bounds, pinned archive selection and preserved review decisions.
- Replay the prior public batch against the previous target and current main with
  a stub assessor. Check that all three lexical alternatives and the three functions
  on the feedback path fit and that a deferred result stays deferred.
- Check signed commits, repository gates, CI and review before merging.

## Deployment plan

Run a focused refresh on main. Compare the published assessment and receipt with
signed state. Evaluate pilot eligibility separately. Keep recurring implementation
disabled until a measured, reviewed merge has a verified adoption record.
Omit the key for ordinary refreshes. Revert this change to restore prior selection.

## Related work

Extends the discovery and signed publication work in #3064 and #3131.

## Checklist

- [x] Existing collection, file and review limits retained
- [x] Regression tests and offline replay passed
- [x] Operator instructions updated
- [x] No change to adoption decisions or recurring implementation
