<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-contract): versioned job API requests and the class-3 ADR

## Overview

First PR for issue #2508, a hosted job API through which a consuming application runs published miniforge
workflows and follows them to a result. It adds the opt-in `job-contract` component with closed Malli schemas for
the `/v1` request bodies and their JSON projection. The ADR in `docs/architecture/job-service-api.md` declares the
API a class-3 surface and sets its versioning and deprecation plan. Response records and the request hash follow in
the second PR (branch `feat/job-contract-responses`). No endpoint, store or service exists yet. The identity ports
PR (#2754), which owns the run actions, has merged to `main`.

API surface class 3: customer extension, flat JSON under `/v1`.

## Layer

Foundations. Base branch: `main`.

## Motivation

The service, its store and the reference client all need one agreed shape for what crosses the wire, and that shape
is a long-lived commitment once a consuming application depends on it. Fixing it first, with the refusals tested,
means later PRs build on values rather than invent them.

Two boundaries shape the contract:

1. A job is a run of a published miniforge workflow, the same thing `mf run` runs. A submit names the workflow by id
   and version and carries its inputs. There is no caller-defined profile and no repository, tool or limit
   entitlement in the contract.
2. Identity and authorization are the `caller-identity` ports, `Authenticator` and `Authorizer`. That component
   owns the run actions (`:run/submit`, `:run/read`, `:run/control`, `:run/approve`, `:run/accept`); the contract
   only maps each control kind to one of them. No request field can name a tenant, role, scope, grant,
   entitlement, approval or acceptance.

## Changes in Detail

1. `spelling`: kebab-case keywords in EDN, snake_case strings on the wire. A key or enum value spelled any other way
   is left as sent, so a closed schema refuses it instead of reading an alias. Instants parse strictly as ISO-8601.
2. `schema`: request bodies. Both carry `api_version`.
   1. `SubmitRequest` holds `workflow` (`id` and a `MAJOR.MINOR.PATCH` version), `inputs` (any JSON object) and
      optional `resources` (`cpu_millicores`, `memory_mib`).
   2. `ControlRequest` holds a control id, a kind, the expected job state and a payload. Each kind fixes which
      payload fields it takes, which state it binds to and which action it needs. The expected policy revision is
      `caller-identity`'s `PolicyRevision`, opaque to miniforge; the candidate hash stays a sha256 hex digest.
   3. JSON numbers stay within a double's range and are never ratios, and text fields hold more than whitespace.
      The reader never makes a ratio; a record holding one is refused on writing, since Cheshire would write it as
      a double.
3. `wire`: reads a body as exactly one JSON value, then decodes and validates it against its schema.
   1. Cheshire checks the text: no repeated key, and no raw control character inside a string (its default lets one
      through).
   2. clojure.data.json then reads the value with decimals as BigDecimal, so `9007199254740992.0` and
      `9007199254740993.0` stay distinct. This follows `phase-opsv`'s `json_document` and works under Babashka.
   3. A string or object key holding an unpaired UTF-16 surrogate or a noncharacter (U+FDD0 to U+FDEF, and the last
      two code points of every plane) is refused at any depth, as I-JSON (RFC 7493 §2.1) requires. A UTF-8 encoder
      would turn an unpaired surrogate into `?`, so two requests could otherwise hash alike.
   4. An unsupported `api_version` is refused before the shape check.
   5. Writing validates first and refuses those code points too, so an undeclared field, a ratio or text I-JSON
      forbids is never sent.
4. `interface`: the request schemas, `control-action`, `read-submit`, `read-control`, `read-value` and
   `write-value`.
5. Wiring. The identity ports PR created the opt-in `job-service` project. This PR adds `job-contract` to the
   project's deps, its `workspace.edn` entry, the root dev and test paths, and the opt-in brick set in
   `opt_in_profile_test`.
   `caller-identity` is a `src` dependency, for `PolicyRevision`, and `org.clojure/data.json` reads decimals.
6. `docs/architecture/job-service-api.md`: the class-3 ADR.
   1. The boundary between miniforge and the `Authenticator` and `Authorizer` ports, what each answers, and the
      policy revision as the `Authorizer`'s opaque label.
   2. The endpoint list, closed requests and responses, idempotency and the error body.
   3. The versioning plan, with six months proposed as the deprecation window for the first stable version.
   4. Provisional state values, to be confirmed by the run model PR, and the open item on workflow inputs.

## Design Notes

1. Controls carry `api_version` as submits do, so an older service answers a control written to a later revision
   with an unsupported version instead of an unknown field.
2. A limit above the service's ceiling is to be refused, never lowered quietly. The ceilings live in the service,
   not in the contract.
3. The instant reader in `spelling` is used only by the response records in the second PR. It has its own test here.
4. The run actions are defined once, in `caller-identity`. A test checks that every control kind's action is one of
   them, so a new kind cannot introduce an action the `Authorizer` does not know.
5. The policy revision is defined once too. A third-party `Authorizer` may name its policy with a bundle version or
   an etag, so the contract takes `PolicyRevision` (visible ASCII, 1 to 256 characters) rather than requiring a
   hash. The port refuses any revision outside it, so every revision a decision carries fits on the wire.

## Testing Plan

1. Brick tests: 17 tests and 208 assertions, passing on the JVM and under Babashka. They cover forged authority and
   entitlement fields at every level of both request bodies, unknown fields and other spellings, version-first
   refusal for submits and controls, workflow and limit shapes, control kinds and their actions, one-value JSON
   bodies, write-back of every request kind, strict instant reading, and policy revisions: `bundle-42` and 256
   characters read and write back, while a space or 257 characters is refused on reading and on writing.
   Four tests cover the fixes from review. A raw newline or tab in a hand-written body is refused while the escaped
   body reads. An unpaired surrogate as a value, a key, deep inside, trailing a string, as a low surrogate or in a
   reason is refused on reading and writing. So is a noncharacter (both ends of U+FDD0 to U+FDEF, U+FFFE, U+FFFF,
   U+1FFFE and U+10FFFF) as a value or a key, while an emoji and the code point beside each noncharacter range
   round-trip. The two decimals above stay distinct through reading, writing and reading again. A ratio is never
   written, while the same value as a decimal is written with every digit.
2. Mutation checks: each mutant of a refusal guard is run against the brick tests. All but one fail named tests,
   including a new control kind whose action `caller-identity` does not own, and an expected policy revision
   loosened to any string or narrowed to sha256 hex. So do dropping the code-point check on reading or writing,
   letting noncharacters or lone surrogates through, refusing only the BMP's noncharacters, widening the ranges by
   one code point, admitting ratios, restoring Cheshire's control-character default, and reading decimals as
   doubles. Opening `ControlPayload` survives, because the per-kind payload check refuses the same unknown keys.
3. `opt_in_profile_test`: 2 tests and 7 assertions. Dropping `job-contract` from the project, or adding it to the
   `miniforge` project, each fails a test.
4. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Depends on: the identity ports, #2754, merged to `main`.
3. Follow-up: response records and the request hash, branch `feat/job-contract-responses`.

## Checklist

- [x] Request values and their JSON projection, with tests
- [x] Class-3 ADR with the versioning and deprecation plan
- [x] Opt-in project wiring and its guard test
- [ ] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
