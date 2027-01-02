<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# test(sandbox): verify inspection withdrawal through delivery

## Overview

Run the [inspection checks](../sandbox/inspection.md) with one
command. Test-only changes. The production binding stays unchanged.

## Motivation

The review on #3824 asked for verification of the embedding host.
A manual checklist did not distinguish existing regression coverage
from checks that depend on the selected deployment.

## Changes in Detail

Group the existing tests with new MCP stream cases. Require a successful
control read, then change authority before delivery. Confirm that the
guard returns a denial and the next connection receives no bytes.
Exercise both result representations and reject false positives from
unavailable lookups, unchanged authority or exceptions.

## Testing Plan

Run `bb test:sandbox-inspection`, the project integration checks,
Polylith, lint and the normal repository test plan. Check that an
ignored withdrawal and a broken authority lookup fail the probe.

## Deployment Plan

No service configuration or grant changes. To roll back, revert the
test task, probe and documentation together. Existing tests remain
available individually.

## Related Issues/PRs

Part of #3169 and #3162. Follows #3824 and #3823.
