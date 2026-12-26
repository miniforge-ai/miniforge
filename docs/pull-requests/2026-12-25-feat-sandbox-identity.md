<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox): Authenticate local operators and qualify isolated assignments

## Overview

Add two opt-in entry points for N16 §2. One authenticates a request from an explicitly
enrolled local operator. The other tests assignment verification in isolation.

## Motivation

A caller name or loopback address cannot establish the owner. External groups have
meaning only within their enrolled source and the customer's reviewed policy.

## Changes in Detail

- Require an absolute, private POSIX key file in an owner-only directory. Reject
  symlinks, multiple hard links and unsafe permissions. Reopen on each request.
  Compare OS principals using the runtime signing component's owner probe.
  Before JVM startup, set `java.io.tmpdir` to a private mode 0700 directory
  owned by the service account under trusted ancestors, outside the key directory.
  Refuse startup if this cannot be established. The probe caches its first
  successful result. Restart after correcting a misconfiguration. A sticky
  directory alone is insufficient because its owner can replace the probe.
  The service must protect parent directories and ACLs and bind the observed request.
  Use a single service JVM. Hold the same monitor for authentication and
  rotation. Wrap every key change in `(locking federation/local-credential-lock ...)`.
  Stop the service before external edits. The lock cannot exclude other
  processes. Another process running as the same OS user can use the credential.
- Authenticate through caller-identity. No Jobs run permissions accompany the key.
  Timestamp skew alone allows a repeated request inside the window. Bind the
  observed method, target, identity, key and body digest. Authorize every read.
  Use durable idempotency and recovery for mutations, including after restart.
  Never dispatch again on a matching retry or reuse a browser bootstrap proof.
- For isolated qualification, pin issuer and subject, tenant, audience, key custody
  and allowed groups. Require a complete signed assertion per enrolled source,
  including sources that could supply a denial. Retain verified tenant and
  audience in each private source record, keyed by issuer and subject.
- Advance the aggregate observation revision whenever visibility or data changes.
  A source watermark alone cannot invalidate an earlier page continuation.
- Rebuild the snapshot at every check. The harness supplies the trusted clock,
  operation-specific freshness limits, live observations and revocation watermarks.
  The harness creates a fresh evaluation UUID before checking sources. Only a live
  response can name that evaluation. Never relabel cached evidence. Timestamp
  equality cannot prove freshness. Every observation, cached or live, must pin
  the lowercase SHA-256 digest of the canonical signed assertion including the
  signature and its key ID. Compute the pin from the original source response.
  Elevation requires live confirmation from every enrolled source because
  another source could supply a denial.
- Pin every accepted verification key by its custody ID. Reject unnamed
  signatures and any ID shared by different issuers, including retained keys.
  Retirement removes the ID from trusted enrollment.
- In isolated qualification, cap each assertion at 1,024 external group IDs
  and each label or signature field at 2,048 UTF-16 code units. Reject larger
  inputs before key lookup. These are local harness limits. The harness must
  bound bytes and nesting before decoding and bound trusted enrollment size.
  Keep remote assignment traffic disabled.

## Testing Plan

Exercise permissions, replacement, wrong identity and signed requests. Verify assignment
withdrawal against the relation checker, including colliding group names, incomplete
observations, expiry, unavailable custody and bad signatures. Run the Jobs integration
suite, opt-in checks, Polylith checks and full tests.

## Deployment Plan

No route, server enrollment, new default dependency or remote traffic. Keep the
qualification harness isolated. Revert this registration and component together
before any dependent integration. N6 server qualification remains open.

## Related Issues/PRs

- [Identity and assignments](https://github.com/miniforge-ai/miniforge/issues/3164)
- [Checker](https://github.com/miniforge-ai/miniforge/pull/3426)
- [Sandbox](https://github.com/miniforge-ai/miniforge/issues/3162)

## Checklist

- [x] Cover local refusal and credential rotation.
- [x] Exercise revocation and source isolation with synthetic identities.
- [x] Leave remote access disabled.
