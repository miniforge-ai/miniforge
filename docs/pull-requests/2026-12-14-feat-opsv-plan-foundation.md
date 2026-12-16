<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): expose read-only experiment plan assessment

## Overview

Expose the pack, its canonical hash, and the same risk assessment used by
the OPSV workflow's PLAN phase. This is the application foundation for the
N5 `fleet opsv plan` command, not the CLI or its gate-status presentation.
The assessment is API surface class 1 (internal EDN).

## Motivation

Operators need to inspect the assumptions and risk of a declared experiment
without starting a workload. Direct inspection and the workflow must not
compute different risk or provenance from the same plan.

## Changes in detail

Reuse the OPSV pack and risk contracts and share the assessment across
both paths. Missing or invalid required input is refused; no runtime,
publication, experiment authority, or gate verdict is provided by this
interface.

## Testing plan

Exercise valid and malformed planning input in Java and Babashka, compare the
assessment with the seven-phase simulated workflow, and run normal hooks.

## Deployment plan

Application layer, based on current `main`. No external effects or CLI
activation. Wire the operator command and real gate-status presentation
separately using this assessment.

## Related issues and PRs

- [N7 workflow requirements](../../specs/normative/N7-Operational-Policy-Synthesis.md#3-workflow-requirements)
- [N5 OPSV commands](../../specs/normative/N5-cli-tui-api.md#opsv-commands-n7)

## Checklist

- [ ] Focused runtime and standards checks
- [ ] Hosted CI and both reviews green
