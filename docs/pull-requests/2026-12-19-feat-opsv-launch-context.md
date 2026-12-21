<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Order experiment context updates with synchronous launch

## Overview

Give the trusted host one place to publish policy changes and read current
experiment state. The host can hold that state stable for a single transport
handoff. It releases the permit before waiting for a response.

## Motivation

An earlier approval cannot prove policy is still current after a storage read.
The final handoff needs a stable snapshot and a fresh grant lifetime check.

## Changes in detail

- Keep the context private. Give the host a reader and a separate update function.
- Serialize publication and the synchronous handoff on the same monitor.
- Use the existing grant admission lock for the last durable read and
  submission. A completed revocation denies start. A competing revoker
  can receive a conflict and must retry, not report a successful revocation.
- Take the policy monitor only after that read. Charge elapsed time to
  the grant and release both locks before observing the response.
- Prepare the request before admission. Run the actual transport start under
  the permit for replica, load and restoration operations. Track the commit
  from before proposal through final audit, including after the permit ends.
- Keep public provider callbacks synchronous. Only the governed paths use
  the split handoff. Neither workflows nor providers select the policy.
- Use the host publisher in the mocked experiment fixtures.

## Testing plan

Check publication order with a pending response. Exercise both runtime suites
for launch, restoration and load. Check expiry during storage reads and
revocation during a clock read. Assert the HTTP call order and deny a
changed policy without starting a request. Expire the grant while the sender
waits for the permit. Stop after replica and load proposal audit. Verify the
retained failure and zero mutations. Race revocation and a policy update
against an actual mocked replica start. Both must be able to complete
while the HTTP response is pending.

## Deployment plan

Keep execution off by default. Use one context source for the run. Route all
policy changes through the update function. Never accept either function as
workflow input. No live cluster access is needed.

## Related PRs

This prepares the launch boundary for PR #3065 and follows PR #3135.

## Checklist

- [ ] Confirm both runtimes and hosted CI.
- [ ] Confirm both reviews on the signed head before merge.
