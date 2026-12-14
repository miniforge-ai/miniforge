<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: scope the OPSV evidence view to a service

## Overview

The run view already labels candidates from sealed N6 evidence. Fleet needs
to know which services that run targeted without guessing from proposal text.

## Changes in detail

Scope the existing read-only view through a linked N3 planning event. Match
the workflow, bundle, pack hash, and retained event ID. Check the sealed
workflow range and event version. Refuse conflicting copies, positions,
and targets.
In a multi-service run, keep candidates proposed in each service view.
The view never labels a verified candidate as the deployed policy.

## Testing plan

Run the existing run-view tests and the service-view tests. Verify foreign
identity, unsealed evidence, missing sequence, and conflicting targets all
refuse. An identical replayed event does not make the targets ambiguous.

## Deployment plan

This application-layer query opens no provider connection and adds no wire
contract or actuation permission. Fleet routing and the TUI remain separate.

## References

- [N5: OPSV drill-down](../../specs/normative/N5-cli-tui-api.md#326-opsv-drill-down-view-n7)
- [N3: OPSV planned event](../../specs/normative/N3-event-stream.md#opsvexperimentplanned)
- [N6: OPSV evidence](../../specs/normative/N6-evidence-provenance.md#28-opsv-evidence-n7)
