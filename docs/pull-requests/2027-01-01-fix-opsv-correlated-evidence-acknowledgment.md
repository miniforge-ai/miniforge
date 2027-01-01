<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-opsv): require a correlated evidence acknowledgment

## Overview

Class 1 internal change to OPSV artifact publication and retained proof.

## Motivation

The publisher accepted a reply containing the artifact ID, even if the
assembly belonged to a different workflow or evidence bundle. A map keyed
by the ID was also mistaken for the required set. N7.VF.2 requires evidence
linkage to the intended bundle.

## Changes in Detail

Share one predicate for the assembly schema, workflow ID, bundle ID and
artifact membership. Use the existing runtime workflow accessor when
publishing and keep the required execution ID on retained reads.

Publication can succeed before acknowledgment fails. Preserve the published
ID for reconciliation, but do not attach an unconfirmed reference to phase
output. The predicate never grants execution authority or repairs evidence.

## Testing Plan

Exercise real local publication and simulated native reads. Return a missing
reply, foreign bundle, foreign workflow, missing status, empty reference set
or a map in place of the set. Require failure, a recoverable artifact ID and
no unconfirmed references. Verify valid preparation, recovery, audit and
terminal evidence still reach their respective consumers.

## Deployment Plan

No migration or live operation. Malformed acknowledgments now fail closed;
inspect the retained ID and the intended assembly before reconciliation.

## Related Issues/PRs

The existing baseline reader exercises this independently of
[#3832](https://github.com/miniforge-ai/miniforge/pull/3832). The same
publication boundary will protect retained load observations.

## Checklist

- [x] Reproduce the false confirmation on main and check the corrected result.
- [ ] Complete both runtime suites and the standards review.
- [ ] Pass hosted checks, automatic review and separate full review.
