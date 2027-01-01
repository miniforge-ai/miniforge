<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Require a fenced source for a fresh recovery launch

## Overview

Launch a new governed subject after a full stop, using a separately admitted recovery identity.

The controller interface is Class 1 and uses internal EDN.

## Motivation

An approved recovery identity alone cannot establish that the source was fenced or that the
selected bytes remain safe. Starting the new subject also requires a new attempt and its own journal.

## Changes in Detail

Verify the consumed approval, both admissions, the current checkpoint and the source's durable full
stop. Require the exact checkpoint producer to be the fenced attempt. A qualified controller checks
containment, restoration and reconciliation. Consume independent start permission and reuse the
initial ownership and journal checks for the new subject. Repeat the safety checks before handoff.

Recovery uses the fixed four-operation deadline from #3748. It covers the destination snapshot and
three source authority checks before publication, after retention and at handoff. Ordinary launches
keep their single-operation deadline. Callers cannot supply a count.

## Testing Plan

Authenticate a source checkpoint under native authority. Use a fresh journal and one-time admission
and launch permissions. Test an active source, substituted approval, uncertain containment, unsafe
state, withdrawal of safety clearance during preparation, and repeated delivery. Recheck the old fence after success.
Count the source reads within the destination guard and verify that replay never opens a second turn.

## Deployment Plan

This path requires an operator-authorized, separately admitted successor. Support only a current
checkpoint produced by the stopped attempt. Leave deployments without qualified custody, protected
state, verified termination, clean restoration and fresh capsule enforcement closed.

## Related Issues/PRs

N2 checkpoint delta section 11 and N8 section 3.5 under #2859, following #3452 and #3324.

## Checklist

- [x] Preserve the terminal source and its evidence.
- [x] Bind the new attempt to the new subject.
- [x] Retain its start receipt before handoff.
