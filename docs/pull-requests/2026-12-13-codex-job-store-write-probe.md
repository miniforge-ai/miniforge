<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-store): probe durable write readiness

## Overview

Part of #2508. A service can check the same ledger used by its job store for
successful durable writes.

## Motivation

A ledger can keep serving trusted history while refusing new writes.

## Changes in Detail

Run a compare-and-set against one reserved entry. A successful probe confirms
that the ledger acknowledged a newer revision. A refused or contested write
provides no readiness evidence. Only adapters with bounded revision storage
participate. The file ledger overwrites the same entry. A journal ledger keeps
its full append-only history and declines this probe.

## Testing Plan

Run the job-store brick suite. The probe regression checks outage, contention,
isolation from job indexes and unchanged authoritative run history.

## Deployment Plan

The probe writes once per call. A deployed composition should run probes at a
bounded rate and expire cached readiness if probes stop succeeding.
