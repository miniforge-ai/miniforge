<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tui-views): retain the evidence link when reopening a workflow

## Overview

API surface class 1. Preserve a completed workflow's evidence bundle ID
in its row snapshot and reconstructed detail. It is a link only.

## Motivation

N3 records a bundle ID at completion. The active workflow received it,
but the shared history reducer discarded it. On reopening or replay the
operator could no longer correlate the workflow to its evidence.

## Changes in Detail

Keep the persistence entry points in use. Move artifact normalization, phase
transitions and detail reduction out of file loading. Separate timeline
selection and workflow summaries from the local event files and index.
Share agent updates, index merging and workflow selection. Localize the
fallback artifact label. This takes the nine-layer namespace down to
three or fewer layers per file.

For a completion with a UUID bundle link, the event workflow must match
the non-nil detail workflow identity. Preserve prior gate results.
An absent or foreign link does not create one. The index still omits
detail; reopening loads the original events.

## Testing Plan

Check active completion, reopening, replay, missing IDs and cross-run
mismatches. Verify compatibility with existing file, index, event and
subscription behavior. Compare the complete results of 200 link-free
histories before and after the separation.

## Deployment Plan

No storage migration, authorization or network access. This does not
open a sealed bundle, claim it is valid, or infer the deployed policy.

## Related Issues/PRs

N3 §3.1, N5 §3.2.6 and N7 §3.2.

## Checklist

- [x] Reproduce both missing links and verify the fix on both runtimes.
- [x] Run strict lint and exercise the unchanged histories.
- [ ] Pass hosted CI and both reviews.
