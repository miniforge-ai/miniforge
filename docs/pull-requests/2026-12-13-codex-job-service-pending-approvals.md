<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): inspect scoped pending approval gates

## Overview

Part of #2508. An inspected job can expose pending gates from the
consuming application's configured approval authority.

## Motivation

Job callers need the current gate and revision before asking for a
decision. The authority owns issuance, expiry and revocation.

## Changes in Detail

Only read an approval snapshot after authenticating the actor and
authorizing the stored run. Require the exact principal, scope, run,
job revision and policy revision from the authorized read. Surface
only closed, unique and unexpired gate records with a matching
policy and any declared candidate hash.

## Testing Plan

Run `clojure -M:poly test brick:job-service`. Cover authorized and
denied reads, wrong scope and revisions, past expiry, a mismatched
candidate, duplicate IDs, and forged accepted fields.

## Deployment Plan

Configure `:read-pending-approvals!` to query the application's
current approval authority. Return an explicit empty snapshot when
the authority has no pending gates, and an anomaly when the
outcome is unknown.

## Dependencies

- #2886 supplies the job service's authorized run lookup.
