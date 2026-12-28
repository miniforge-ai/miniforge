<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm a completed create from local status

## Overview

The enrolled client can return `verified` from `status` when the initial create has a complete,
authorized history. The CLI shows the checked operation snapshot.

## Motivation

An accepted create could progress to ready and still look uncertain to the operator.
The snapshot alone cannot establish that the application passed its checks.

## Changes in Detail

The API surface class 2 client negotiates and signs each event request.
It follows the authorized stream from position one, checks progress and rejects duplicate IDs or cursors.
The API surface class 1 lifecycle verifier supplies the final position.
It compares the history with the snapshot and checks the evidence, operation revision and final cursor.

When the authorized snapshot omits the environment, stop before fetching any history.
A gap or confirmed expiry requires resynchronization. Loss of access stops the read.
No branch resubmits a mutation or returns partial history.

## Testing Plan

Use a real journal to capture an initial create as one response and as seven individual pages.
Run the CLI through the signed client and local handler. Check the exit status, output,
request count and refusal to confirm on expiry, denial, interruption or a mismatched final cursor.
Check the private Unix socket with the minimum response budget.

## Deployment Plan

Install the client with the bounded history verifier. Keep the transport and enrollment pinned
throughout the command. A verified create describes the initial operation only.
Check current permissions, lease and health independently before use.
To roll back, restore the previous client. Preserve the operation and its history.

## Related Issues/PRs

- [Local service and client](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Authorized replay](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Bounded verification](https://github.com/miniforge-ai/miniforge/pull/3597)

## Checklist

- [x] Preserve the existing pending, refusal and failed outcomes.
- [x] Test a verified result and interrupted replay without granting access.
