<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# docs: illustrate attested workflow identity

## Overview

Base branch `main` at `611477651`. The diagrams and story explain a proposed contract.
They can be read independently of the merge order for #2859 and #2847.

## Motivation

A governed run can lose its mode on resume. A saved snapshot alone cannot establish current permission to act.
The operator decision in #2911 makes governed the default and requires explicit signed local mode.

## Changes in Detail

The [three diagrams](../architecture/diagrams/README.md#attested-workflow-identity) trace the original failure,
the protected controller and a change of owner. The [story](../architecture/explainers/the-moon-with-two-noses.html)
uses the fort-building robots to show why an old pass and an old photo have different uses.

## Testing Plan

- Compare the baseline with `resume-argv`, `resume-workflow` and `assemble-initial-context`.
- Check the proposed flow against N1 §2.34, N2 and its checkpoint delta, N3, N4, N5, N6, N8, N10 and N11 in #2859.
- Check the example against the signed resume event. Render all SVGs and inspect the story at desktop and phone widths.

## Deployment Plan

The architecture files use the repository's existing documentation publishing path.
Runtime enforcement needs separate implementation and qualification.

## Related Issues/PRs

- #2848 reports the lost mode. #2859 proposes the signed identity.
- [The operator decision on #2911](https://github.com/miniforge-ai/miniforge/issues/2911#issuecomment-7677587774)
  supersedes the local default allowed in draft N11 §7.1 at `099444c5e`.
  The draft still needs that wording reconciled. Unsigned history cannot authorize continuation.

## Checklist

- [x] Identify the implementation revision and distinguish the proposed contract.
- [x] Include the mode decision, refusal paths and evidence from both attempts.
- [ ] Review the rendered files and settle PR feedback before merge.
