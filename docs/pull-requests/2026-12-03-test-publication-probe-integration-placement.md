<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: place native publication scenarios in project integration

## Overview

Move existing filesystem publication and probe scenarios out of the component unit suite.
Keep their checks while giving each scenario a named helper and canonical test name.

## Layer and dependencies

Test hygiene, branched from main after #2575. No production change or new API.
The descriptor-anchored probe fix for #2555 follows separately.

## Motivation

Real filesystem and native ACL operations belong in project integration.
Keeping them in component tests violates the runtime and isolation boundary.
Separating this cleanup keeps the subsequent probe fix below the PR budget.

## Changes in detail

Move all fourteen filesystem scenarios; retain their assertions and injected fault semantics.
Keep malformed-callback rejection in the component suite with filesystem ports fenced.
Replace multistep anonymous test bodies with named scenario helpers.
Include the moved suite in the native four-runtime packet.

## Testing plan

Run the moved scenarios on both JVM compositions and native/packaged Babashka.
Exercise publication collisions, directory-sync failure, unsupported providers, and cleanup.
Run strict Clojure lint, inferred strata, workspace checks, and normal hooks serially.

The native packet passed 70 tests / 317 assertions in each of the four contexts.
The moved suites passed fourteen tests / 36 assertions; the pure boundary retains three assertions.
A false-acknowledgement control caused four assertion failures and zero errors in each context.
Three exact test-namespace examples passed in each context.

## Deployment plan

Test placement and tooling only; no production behavior or infrastructure actions.

## Related issues/PRs

Precedes the descriptor-anchored probe foundation for #2555 finding4793860321.

## Checklist

- [x] Four-runtime test evidence.
- [x] Post-hook owner standards and adversarial pass.
- [ ] Signed bounded commit; current-head CI, automatic and settled full review.
