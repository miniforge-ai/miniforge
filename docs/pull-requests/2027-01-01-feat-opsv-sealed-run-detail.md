<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(evidence): link service policy state to sealed OPSV run detail

## Overview

Class 1 in-process query for the read-only Fleet drill-down. Keep the
service's candidates separate from the verdict for the whole run.

## Motivation

An operator needs to follow a candidate to its pack, events, evidence,
policy diff and verification criteria. A successful multi-service run
does not prove an individual service passed or that anything was deployed.

## Changes in Detail

Reuse the sealed service lookup, including its workflow, pack, position,
target and replay checks. The service section keeps policy labels and
proposal identifiers. The run section identifies the workflow and bundle,
links the pack and referenced material, and shows convergence iterations,
the verification verdict and criterion results. Do not copy configuration,
grant references, raw measurements or remediation text into navigation data.

These are links, not fetched artifacts or a live progress feed. Event IDs
are not chronological. The host must supply authorized input and enforce
access again when following links. The seal alone does not authenticate a
source. The consumer must treat identifiers as data, not display markup.

## Testing Plan

Exercise the public interface with sealed fixtures and positioned planning
events. Verify failed and multi-service verdicts, unavailable current policy,
conflicting replay, foreign service, missing seal, and data minimization.
Keep the existing run and service queries unchanged.

## Deployment Plan

No external effects, new configuration, persisted format or access grant.
Terminal navigation and live progress are separate changes.

## Related Issues/PRs

- [Service policy view #2860](https://github.com/miniforge-ai/miniforge/pull/2860)
- [N5 §3.2.6](../../specs/normative/N5-cli-tui-api.md#326-opsv-drill-down-view-n7)
- [N6 §2.8](../../specs/normative/N6-evidence-provenance.md#28-opsv-evidence-n7)

## Checklist

- [ ] Check the focused contracts on both runtimes.
- [ ] Verify standards, CI and both reviews on the signed head.
