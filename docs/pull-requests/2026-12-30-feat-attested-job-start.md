<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Launch a claimed job with its original workflow admission

## Overview

A Class 1 internal EDN controller takes initial native ownership of an admitted job and confirms
its signed start before dispatch.

## Motivation

The worker receives a launch after the job service commits admission. Issuing another identity
would lose the job binding. The queue alone cannot grant permission to start.

## Changes in Detail

Load the job through a protected claim reader. Check its run UUID, issuer domain, principal,
workflow revision, policy and request digest against the signed admission. Validate the spec
and intent before consuming permission. Use ordinary first ownership and publication.
Recheck the claim and current permission at handoff.

## Testing Plan

Test native ownership and a signed journal with a previously admitted job. Change each binding,
withdraw authority, replay the launch and lose the job claim during preparation.

## Deployment Plan

Only a qualified controller may supply the claim reader and launcher. Keep the deployment fence
and storage exclusions through handoff. Require grant and capsule enforcement before dispatch.
Use ordinary continuation for eligible recovery. Leave unqualified deployments closed.

## Related Issues/PRs

Follows #3191 and #3742 under N1 section 2.34 and N2 section 8.2 of #2859.

## Checklist

- [x] Reuse the protected admission.
- [x] Keep the job attempt separate from native ownership.
- [x] Preserve the start receipt even if the launch becomes uncertain.
