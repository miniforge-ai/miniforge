<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(work): plan Ariadne disclosure decisions and model admission

## Overview

Queue eight specifications for deciding which information may reach a model provider.
This is the first of two work queue changes. The second covers enforcement at individual transports and handoffs.

## Motivation

A model request needs a decision about its inputs, purpose and recipient.
The existing ownership and engagement specs explicitly leave access decisions to later work.

## Changes in Detail

- Add the disclosure theme and link it to the existing ownership and engagement prerequisites.
- Define the work for source policies, clause normalization, destination bindings and delegated purpose.
- Specify the decision, context lineage, disclosure receipts and exact model request admission.

## Testing Plan

- [x] Parse the Ariadne work files and validate their input and normalized payload schemas.
- [x] Check prerequisite filenames, reverse links and cycles.
- [x] Regenerate the queue with `bb work:queue` and check readiness.

## Deployment Plan

Merge the work queue changes into `main`. Runtime behavior stays unchanged.

## Related Issues and PRs

Base branch is `main`. This PR has no prerequisite PR.
See the [Ariadne adoption RFC](../architecture/rfc-ariadne-adoption.md).

## Checklist

- [x] Reuse the existing tenancy and grant work.
- [x] Keep the normative references in the [theme catalog](../../work/themes.edn).
