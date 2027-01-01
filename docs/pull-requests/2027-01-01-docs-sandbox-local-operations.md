<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(sandbox) — Operate the standalone development client

## Overview

Give local operators a [single guide](../sandbox/README.md) for checking
the independent client and handing off a registered installation.

## Motivation

An operator can replace the client without replacing the service.
Mistaking listener shutdown for a completed drain risks losing work
or access to recovery records.

## Changes in Detail

Document a clean client trial, compatibility results, safe retry
decisions, service drain, rollback and data retention. Identify the
limits of local evidence and server deployment.

## Testing Plan

Build and exercise a jar with a disposable enrollment. Follow the
instructions from an empty home and repeat with a second client
directory. Check the original files after switching back. Check
the service steps against the registered listener and drain tests.

## Deployment Plan

Documentation only. No change to the default installation or API.
No release, enrollment or provider activation.

## Related Issues/PRs

- [Independent distribution](https://github.com/miniforge-ai/miniforge/issues/3170)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone client](https://github.com/miniforge-ai/miniforge/pull/3817)

## Checklist

- [x] Separate client installation from service enrollment.
- [x] Identify when to stop and reconcile.
- [x] Keep operator state separate from disposable binaries.
