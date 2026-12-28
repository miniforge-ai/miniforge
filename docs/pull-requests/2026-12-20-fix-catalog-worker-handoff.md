<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): separate local implementation from trusted PR publication

## Overview

Tell the catalog worker where local implementation ends and which checks the
publisher and GitHub run later. Keep all credentials and permissions unchanged.

## Motivation

The [hosted worker](https://github.com/miniforge-ai/miniforge/actions/runs/50565859893/job/156026686606)
reproduced a baseline failure but treated missing GitHub push access and
unavailable external reviews as prerequisites for local implementation.
The catalog deliberately sets `:create-pr? false` until publication.
The implementer must leave files in its local checkout for the curator.

## Changes in detail

- Describe local edits, tests, PR documentation, review and the release handoff.
- Distinguish local measurements from the pending independent experiment,
  required CI and current-head Copilot review after publication.
- Check that the normalized worker input contains these instructions while the
  factory still disables early publication. Preserve the first sentence used
  to derive the attempt branch name.

## Testing plan

Run the execution, publication, retry, planning and job tests. Verify that the
worker input retains the attempt and baseline. Confirm that early publication
stays disabled.

## Deployment plan

After merge, retry the same unpublished request with its pinned candidate and
baseline. Verify the signed state against the actual result. A worker exit alone
cannot establish adoption. Revert the template and tests together if needed.

## Related work

Completes the worker handoff for #3131 and the retry planning in #3159.

## Checklist

- [x] No change to credentials, permissions or branch ownership
- [x] No change to experiment or approval requirements
- [x] Workflow input and execution options checked together
