<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check process restrictions on the orders workload

## Overview

Add a class 1 check for an independently captured local Kubernetes pod
and its three running containers. Preserve the existing placement and
budget check for callers that need only those observations.

## Motivation

A running container can match the CPU and memory budget while its user,
root filesystem or capabilities differ from the approved settings.

## Changes in Detail

Require a match on placement, resource settings, challenge and full
container identity. Check the namespace enforcement labels and the
provider's pod and container security contexts on the same capture.
Reject host namespace requests, shared process namespaces, automatic
service account token mounts and service links in the pod settings.

Compare the OCI runtime specifications for the workload, API and
database with the expected user and group, absence of additional
privileges and read-only root filesystem. Fail closed if evidence
is incomplete or a capability set is unknown.

## Testing Plan

Change one observation at a time for each role. Include a different
challenge, duplicate runtime ID, missing runtime record, elevated
user, extra group and unexpected capabilities. Reverse the order of
the runtime records to exercise identity matching.

## Deployment Plan

Use an authenticated, bounded observation with unique JSON keys.
Independently verify the kernel controls, network policy, images,
mounts, storage and current authority before use. A passing result
does not qualify the provider or authorize access. On rollback,
withhold access until all required checks are available again.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Runtime inventory](https://github.com/miniforge-ai/miniforge/pull/3618)

## Checklist

- [x] Check all three process specifications.
- [x] Keep process observations separate from permission decisions.
