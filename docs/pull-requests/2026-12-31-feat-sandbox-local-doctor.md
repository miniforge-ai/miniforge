<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check local service compatibility

## Overview

Run `mfs doctor` from the independent Sandbox client to check an
enrolled installation. This command has API surface class 2. It uses
one authenticated capability request over the configured local socket.

## Motivation

The regular capabilities command works even if the service no longer
offers the isolation profile used for new environments. An operator
checking an installation needs to detect that change before use.

## Changes in Detail

Doctor checks the target, tenant, operator, API version, event version
and configured isolation profile. A successful read reports the two
negotiated versions, the selected profile and the advertised operations.
It omits operator and tenant information. The service still checks
authorization for each operation. Discovery cannot establish provider
health, readiness, permissions or qualification.

## Testing Plan

Run the CLI, client, discovery and local socket tests. Check both
missing and incompatible services, incorrect pins, changed profiles,
invalid options and denied access. Confirm one request per check.
Confirm that ordinary capabilities discovery still works after the
service drops an isolation profile.

## Deployment Plan

Upgrade the standalone client. The service protocol stays unchanged.
Exit 3 indicates a local configuration problem. For exit 4, check the
operator enrollment and access. For exit 1, check service availability
and compare `mfs capabilities` with the installed profile. The command
does not install software, submit work or change leases. For rollback
restore the previous client and use capabilities for manual comparison.

## Related Issues/PRs

- [Independent distribution](https://github.com/miniforge-ai/miniforge/issues/3170)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Preserve the discovery contract.
- [x] Require the configured isolation profile.
- [x] Check missing and incompatible services before reporting success.
