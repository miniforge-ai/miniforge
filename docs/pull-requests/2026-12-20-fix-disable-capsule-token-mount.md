<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): disable automatic API tokens in Kubernetes task Pods

## Overview

Set `automountServiceAccountToken: false` in the task Job and check the
server's Job template and the running Pod before accepting the environment.

## Motivation

The host runs kubectl. A task does not need the cluster credential that
Kubernetes may otherwise mount by default. N11 egress §10 item 5 requires
an explicit opt-out.

## Changes in detail

Keep the submitted Job and reference YAML in sync. At both readbacks,
require a boolean false and reject projected service account tokens.
Do not adopt an uncertain resource, retry creation, or delete it by name.

## Testing plan

Check the serialized request, mutated Job receipts and Pod observations
using the offline executor fixtures on Babashka and Java. Exercise missing,
malformed and enabled settings and explicit token projection.

## Deployment plan

New tasks cannot rely on an implicit cluster credential. Review admission
webhooks before rollout. Refusing a receipt does not undo creation: inspect
the provider for unresolved workloads. Existing Pods do not change. These
checks do not establish egress isolation or revoke existing credentials.

## Related PRs

Complements #3175 and #3176. It does not change full-stop authority.

## Checklist

- Verify the request and both readbacks.
- Require CI and both current-head reviews.
