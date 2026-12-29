<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): let a retry inspect a signed proposal on its pinned baseline

## Overview

Allow a maintainer to supply a signed example when manually retrying an
unpublished failure. The read-only worker inspects the diff as untrusted
evidence. The factory still implements, tests and reviews the change.

## Motivation

The [last worker](https://github.com/miniforge-ai/miniforge/actions/runs/50577715706/job/156063906340)
found overlapping sends under a blocked transport. A retry must reproduce the
original baseline. A fix on a later main revision would miss that comparison.

## Changes in detail

- Reject a proposal without a retry ID before claiming work. The worker checks
  the ID and retry history, branch tip, GitHub signature and sole parent.
- Require regular file additions or edits under the publication rules,
  including PR documentation. Limit the diff in the prompt to 32 KiB.
- Keep the proposal outside the catalog request. No proposal checkout, direct
  publication, new credential or change to scheduled selection.

## Testing plan

Run catalog execution, planning, publication, job and retry tests. Check
ordinary input, forged evidence, mismatched attempts, wrong parent, unsigned
or missing tips, protected paths, links and oversize prompts.

## Deployment plan

After merge, use `proposal_sha` with `retry_id` on a failed attempt. A bad
proposal fails the worker before model execution. Omit the proposal to use
the existing retry path. Keep scheduled implementation off until a signed
adoption matches the reviewed commit and independent experiment.

## Related work

This worker change builds on the retry guidance in #3159 and handoff in #3172.

## Checklist

- [x] Preserve the frozen request and original baseline
- [x] Keep proposed code out of privileged jobs
- [x] Retain factory review, paired experiments and merge checks
