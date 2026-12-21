<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-contract): response records and the request hash

## Overview

Second PR for issue #2508, the hosted job API through which a consuming application runs published miniforge
workflows. The first PR (branch `feat/job-contract`) adds the `job-contract` component with the request bodies, their
JSON projection and the class-3 ADR, on top of the identity ports PR (#2754), now merged to `main`. This PR adds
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
   whitespace and uuid case leave it unchanged; a submit and a control never share one. The first PR decodes
   numbers exactly: `2` as a long, `2.0` and `20e-1` as BigDecimals that keep their scale. So the hash first gives
   every number one exact form. An integral value becomes a long when it fits, else a BigInt, the type the wire
   reads a larger integer as; any other decimal loses its trailing zeros. `2`, `2.0`, `2e0` and `20e-1` hash
   alike, as do `2.5` and `2.50`, `0` and `-0.0`, and `1e30` and its 31 digits. `9007199254740992` and
   `9007199254740993` do not, with or without `.0`.
3. `interface`: exports the four records and `request-hash`.
4. Wiring: `content-hash` joins the component's deps, the `job-service` project and its `workspace.edn` entry. The
   first PR leaves it out because nothing there calls it.

## Design Notes

1. The state values are provisional until the run model PR confirms them, as the ADR records.
2. `WorkflowDescriptor`'s `input-schema` stays empty until workflows can declare inputs, an open item in the ADR.
3. The hash of the fixture submit is pinned in a test. Changing the hashed form would break retries of jobs admitted
   before the change, so the pin makes such a change visible. Exact decimal decoding moved it once, from
   `ee03b281…` to `21d4ffd0…`, because the fixture's 2.5 now decodes as `2.5M`. No hash had been stored, so the
   request tags stay at v1. Giving integral numbers one form did not move it. A second pin, a submit holding 10^30,
   fixes the form an integer beyond a long hashes in.
4. `content-hash` encodes strings as UTF-8, which writes a lone surrogate as `?`. The first PR refuses unpaired
   surrogates and noncharacters on reading, so two requests that differ only that way never reach the hash.
5. `content-hash` prints with the caller's printer bindings pinned, since #2760. A test here checks that under
   `*print-length*` 0 a submit, the same value hashed as a control and another submit keep their own hashes, and
   the fixture submit keeps its pinned one. `*print-namespace-maps*` still reaches the digest; #2760 leaves that
   setting as an open decision.

## Testing Plan

1. `record_test`: 5 tests and 19 assertions. Each record round-trips through JSON; a job's wire keys, enum values,
   instants and uuids are spelled as the ADR says; a job with an undeclared field or state is never written; an
   impossible date, an instant without a zone or a hyphenated key is refused on reading. The fixture job carries
   the policy revision `bundle-42`; a revision with a space, on the job or on its approval, is never written.
2. `digest_test`: 7 tests and 21 assertions. The hash ignores JSON spelling, including how a number is written
   (integer, decimal or exponent, and zero's sign), and the caller's printer bindings. It follows content, array
   order and every digit of a number, separates request kinds and matches both pinned values; an unknown kind is a
   programmer error. A prompt holding a lone surrogate is refused, where the same prompt with
   `?` reads and hashes.
3. Mutation checks against the brick tests: opening the `Job` map, skipping validation before a write, accepting an
   instant without a zone, dropping the kind tag from the hash and hashing an unknown kind each fail named tests. So
   do hashing a number with its trailing zeros or as a double, keeping integral decimals as decimals, making every
   integral value a BigInt or a long, keeping a BigInteger, and `content-hash` printing with a plain `pr-str`.
   Leaving integers out of the normalization survives, as an equivalent mutant: the reader already yields a long
   or a BigInt, the form the hash would give them.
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
