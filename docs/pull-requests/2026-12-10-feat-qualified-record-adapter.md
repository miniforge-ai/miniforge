<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Operate on records through a retained qualified root

## Overview

Connect a live qualified-root handle to the fixed run-record worker.
Only the original qualified directory identity can admit the worker.

## Layer

Storage boundary and its public adapter. Base branch: `main`.
The qualification and worker prerequisites have merged.

## Motivation

Resolving a pathname does not preserve the directory qualified for storage.
The adapter must verify identity again and shut down the worker it owns.

## Changes in Detail

Validate the opaque request and explicit byte and time bounds.
Admit the native identity before sending the request to a ready worker.
Bound each frame and check reply content, checksum, exit status, and clean EOF.
Keep cleanup failures distinct from confirmed operation outcomes.
Report unconfirmed worker termination with the exchange failure as context,
whether the exchange throws or returns a failure. Fatal errors and interrupts
keep precedence.
Refuse released handles and check the handle remains live after the exchange.

## Testing Plan

Run native storage and protocol fixtures in both JVM products and both Babashka modes.
Exercise reserve and read, root replacement, timeouts, and owned-worker cleanup.
Verify that a named-pipe lock returns the worker's refusal without creating a record.
Use disposable local directories and child processes.

The CI round trip supplies a controlled media profile because hosted runners
do not meet the production storage profile. It still uses the native pin,
publication and cross-runtime lock probes, and record worker. Native media
refusal tests and production qualification are unchanged.

## Deployment Plan

No live infrastructure changes. This adapter does not admit runs or interpret authority records.

## Related Issues/PRs

Builds on #2555 and #2768. Kernel adoption and full-stop behavior remain separate.

## Checklist

- [x] Reapply the adapter on merged main and preserve the native suites.
- [ ] Complete the runtime checks, CI, and both reviews.
