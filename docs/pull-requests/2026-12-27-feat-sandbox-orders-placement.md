<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Pin the local orders services and divide their resource budget

## Overview

Resolve the local orders definition into a private database and API pair.
Account for both services before assigning resources to the workspace.

## Motivation

Changing an image, command or probe after review could run a different application.
Giving the workspace the entire allowance would exceed the approved totals.

## Changes in Detail

The API surface class 1 resolver pins each service specification in the trusted catalog.
It reproduces the selected data profile and checks the approved digest on replay.
The first local installation uses an imported image under the localhost registry name.
The service checks only establish that the two local ports accept connections.

## Testing Plan

Exercise all three data profiles, changed inputs, swapped services, invalid limits
and an unavailable isolation level. Sum the assigned resources and compare them
with the approved totals. Run Polylith, focused tests and the stable suite.

## Deployment Plan

Only use an independently verified local Kubernetes installation.
Recheck the target and approved plan before dispatch. Supply fresh credentials
per environment and perform the separate application read before readiness.
Disable new placements on rollback and retain existing cleanup records.

## Related Issues/PRs

- [Orders definition](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep credentials out of the plan.
- [x] Keep the default projects unchanged.
