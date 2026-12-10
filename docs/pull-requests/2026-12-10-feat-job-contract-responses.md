<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-contract): response records and the request hash

## Overview

Second PR for issue #2508, the hosted job API through which a consuming application runs published miniforge
workflows. The first PR (branch `feat/job-contract`) adds the `job-contract` component with the request bodies, their
JSON projection and the class-3 ADR, on top of the identity ports PR (`feat/caller-identity-ports`). This PR adds
the response records the service will send and the request hash that makes submits idempotent.

API surface class 3: customer extension, flat JSON under `/v1`.

## Layer

Foundations. Base branch: `feat/job-contract`. Once that PR merges, this one targets `main`.

## Motivation

The ADR promises closed responses: a record that does not match its schema is never sent, and clients ignore fields
they do not know. The records give those promises a schema to check against. The idempotency rule in the ADR (same
key and same request hash, same run) needs a hash that does not change with JSON spelling.

## Changes in Detail

1. `record`: closed schemas for `Job`, `WorkflowDescriptor`, `ServiceDescriptor` and `ErrorBody`.
   1. A job's execution, environment, domain and delivery states move independently, so a finished execution
      says nothing about whether its result was accepted.
   2. Cancellation and cleanup keep requested, applied and verified times apart.
   3. Pending approvals bind to a policy revision and, when they guard a candidate, to its hash. A policy revision,
      on a job or an approval, is `caller-identity`'s `PolicyRevision`: the `Authorizer`'s own label, opaque to
      miniforge. Candidate and history hashes stay sha256 hex.
   4. Instants are `java.time.Instant` in EDN and ISO-8601 UTC strings on the wire.
2. `digest`: the request hash is the content hash of a request's decoded value, tagged by request kind. Key order,
   whitespace and uuid case leave it unchanged; a submit and a control never share one.
3. `interface`: exports the four records and `request-hash`.
4. Wiring: `content-hash` joins the component's deps, the `job-service` project and its `workspace.edn` entry. The
   first PR leaves it out because nothing there calls it.

## Design Notes

1. The state values are provisional until the run model PR confirms them, as the ADR records.
2. `WorkflowDescriptor`'s `input-schema` stays empty until workflows can declare inputs, an open item in the ADR.
3. The hash of the fixture submit is pinned in a test. Changing the hashed form would break retries of jobs admitted
   before the change, so the pin makes such a change visible.

## Testing Plan

1. `record_test`: 5 tests and 19 assertions. Each record round-trips through JSON; a job's wire keys, enum values,
   instants and uuids are spelled as the ADR says; a job with an undeclared field or state is never written; an
   impossible date, an instant without a zone or a hyphenated key is refused on reading. The fixture job carries
   the policy revision `bundle-42`; a revision with a space, on the job or on its approval, is never written.
2. `digest_test`: 5 tests and 7 assertions. The hash ignores JSON spelling, follows content and array order,
   separates request kinds and matches the pinned value; an unknown kind is a programmer error.
3. Mutation checks against the brick tests: opening the `Job` map, skipping validation before a write, accepting an
   instant without a zone, dropping the kind tag from the hash and hashing an unknown kind each fail named tests.
   So do loosening a job's or an approval's policy revision to any string, or narrowing it to sha256 hex.
4. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Base: the first job-contract PR, branch `feat/job-contract`.

## Checklist

- [x] Response records and the request hash, with tests
- [ ] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
