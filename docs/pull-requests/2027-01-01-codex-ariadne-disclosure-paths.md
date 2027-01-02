<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(work): plan Ariadne disclosure checks across transports and handoffs

## Overview

Queue eight specifications for applying the disclosure decision to outbound requests and shared work.
This is the second of two work queue changes.

## Motivation

A fallback model can have a different recipient. A summary can carry restrictions from several customers.
Each handoff needs a fresh check against the inputs and the actual destination.

## Changes in Detail

- Specify checks before ranking model candidates and before dispatch through HTTP, agent CLIs and hosted workers.
- Cover blackboard projections, outbound tools, publication and authorized policy transformations.
- Specify end-to-end tests using synthetic customers with incompatible provider policies and recording transports.
- Link the new work to context lineage, receipts and model admission and update the generated queue.

## Testing Plan

- [x] Parse the Ariadne work files and validate their input and normalized payload schemas.
- [x] Check prerequisite filenames, reverse links and cycles.
- [x] Regenerate the queue with `bb work:queue` and check readiness.

## Deployment Plan

Merge the work queue changes into `main`. Runtime behavior stays unchanged.

## Related Issues and PRs

Base branch is `main`. Depends on [#3848](https://github.com/miniforge-ai/miniforge/pull/3848) (merged).
See the [Ariadne adoption RFC](../architecture/rfc-ariadne-adoption.md).

## Checklist

- [x] Reuse the existing tenancy and grant work.
- [x] Keep the normative references in the [theme catalog](../../work/themes.edn).
