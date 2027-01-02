# docs: Plan persistent degradation and bounded autonomy

## Overview

Align reliability planning with the existing degradation manager and the N1 autonomy table.

## Motivation

An authority mapping or a restart can undo a safety limit unless the active posture survives.

## Changes in Detail

- RN-05 covers persisted transitions and restoration before admission.
- RN-07 intersects all applicable ceilings with domain permissions.

## Testing Plan

Compare the DAG to both work items and check the A0 default and A3 restrictions against N1.
Parse EDN, regenerate the queue and check dependency order and Markdown.

## Deployment Plan

Documentation only. Runtime changes and their regression tests ship separately.

## Related Issues/PRs

- Base branch is `main`.
- Depends on #3860

## Checklist

- [x] Keep this change limited to work planning.
- [x] Include negative cases in the acceptance criteria.
