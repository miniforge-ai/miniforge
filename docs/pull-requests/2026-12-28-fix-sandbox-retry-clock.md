<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Recover a recorded request after clock correction

## Overview

An identical create retry can confirm the recorded observation when the service clock moves behind admission.

## Motivation

A caller may lose the acknowledgement of a durable request. A clock correction must not prevent recovery
or cause a second observation.

## Changes in Detail

The class 1 lifecycle interface validates both instant types. The journal compares the clock with admission
under the transition fence only when the initial observation is absent. A retry matches the original
admission and signed observation, including after payload expiry. A premature new write returns the
journal's unavailable result and leaves the stream empty.

## Testing Plan

Test a premature first write, a delayed first write, a backwards clock, and a retry after expiry.
Check that the revision and payload stay unchanged. Reject altered facts, a different admission time
and a timestamp of the wrong type.

## Deployment Plan

Deploy the lifecycle component with existing signed state. No migration is needed.
Roll back by restoring the prior component. Preserve both ledgers and wait for clock recovery before retrying.

## Related Issues/PRs

- [Admission and replay](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Recording time](https://github.com/miniforge-ai/miniforge/pull/3599)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Preserve the first recording instant and retention boundary.
- [x] Include positive and negative recovery cases.
