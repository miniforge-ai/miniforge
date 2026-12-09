<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Require catalog App capabilities before claiming work

## Overview

Require the complete catalog App role before claiming work or starting the builder.

## Motivation

The release App has no pull-request permission. An existing maintenance run also failed to access miniforge.
A contents-only token could fail after a paid implementation run.

## Changes in Detail

Use the pinned v3 token action. Configure its public client ID through OSS_IMPROVEMENT_APP_CLIENT_ID.
Use OSS_IMPROVEMENT_APP_PRIVATE_KEY when configured, otherwise the existing organization CI_BOT_WRITE_PEM.
Each token is restricted to miniforge and revoked at job completion. The worker receives no App credentials.

| App permission | Required level |
|---|---|
| Contents | Write |
| Pull requests | Write |
| Actions | Read |
| Checks | Read |
| Commit statuses | Read |

## Testing Plan

A hosted control first minted contents-read access with the known read-only App.
The same credentials then failed a pull-request-write request with HTTP 422 because the installation lacks that permission.
The capability request therefore stops before catalog work. Workflow tests verify the exact scope and credential boundary.
Actionlint and normal repository hooks pass. The development contracts pass five tests with 101 assertions.

## Deployment Plan

Main is the base branch. Keep OSS_IMPROVEMENT_ENABLED false until App access and a complete hosted cycle pass.
The default configured App is ci-bot-write. Its installation currently covers the website and lacks the additional
permissions above.
An owner must approve the added permissions and ensure the installation includes miniforge.
A dedicated App can use the configured client ID and matching private-key override instead.

## Related Issues/PRs

This completes the credential wiring for #2604 and #2601.
The hosted permission control is [run 47319659335](https://github.com/miniforge-ai/miniforge/actions/runs/47319659335).

## Checklist

- [x] Verify granted and rejected token requests on GitHub-hosted runners.
- [x] Run workflow lint, development contracts, and normal hooks.
- [ ] Approve App access and complete the hosted improvement cycle before enabling scheduled work.
