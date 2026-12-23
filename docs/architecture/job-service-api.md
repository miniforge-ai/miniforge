<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ADR: the hosted job API is a class-3 surface under /v1

Status: accepted, for issue #2508. Rule: `standards/miniforge/frameworks/api-surface-classes` (dewey 332).

## Context

A consuming application submits development jobs to a separately deployed Miniforge service and follows them to a
result. A job is a run of a published miniforge workflow, the same thing `mf run` runs. The application is a third
party: it is not built with Miniforge and must not hold engine or Kubernetes authority. Its callers may live in any
language and are upgraded on their own schedule.

## Boundary

1. Miniforge owns the run lifecycle: admission, execution, controls, approvals, acceptance, delivery and the records
   of each.
2. The consuming application's identity model plugs in through the two ports of the `caller-identity` component.
   `Authenticator` turns a request's authentication material into the caller, the principal it acts for and that
   principal's tenant. `Authorizer` answers whether that acting context may take a run action on a run.
3. `caller-identity` owns miniforge's run actions: `:run/submit`, `:run/read`, `:run/control`, `:run/approve` and
   `:run/accept`. The contract maps each control kind to one of them: cancel and input to `:run/control`, the
   approval and acceptance decisions to `:run/approve` and `:run/accept`. It holds no tenant, role, membership,
   directory or entitlement shape; those stay behind the ports.

## Decision

1. The job API is an API surface of class 3, customer extension. Every endpoint is a long-lived commitment.
2. Paths sit under `/v1`. Bodies are flat JSON: snake_case keys, enum values as snake_case strings, instants as
   ISO-8601 UTC strings, ids as strings. No EDN, Transit or namespaced key crosses the wire.
3. The values live in the `job-contract` component as closed Malli schemas over EDN with kebab-case keys. The
   wire projection there is the only translation between the two spellings.
4. Endpoints:
   1. `GET /v1` (service descriptor), `GET /v1/workflows` (the workflows the caller may run),
      `GET /v1/schemas/{name}`.
   2. `POST /v1/jobs` with an `Idempotency-Key` header, `GET /v1/jobs/{run_id}`, `GET /v1/jobs/{run_id}/events`.
   3. `POST /v1/jobs/{run_id}/controls`, `GET /v1/jobs/{run_id}/controls/{control_id}`.
   4. `GET /v1/jobs/{run_id}/artifacts`, its `/{id}` and `/{id}/content`, and `GET /v1/jobs/{run_id}/receipts`.
   5. `GET /v1/health/live` and `GET /v1/health/ready`, the only endpoints that need no authentication.
5. A submit names a workflow by `id` and `version` and carries `inputs`, a JSON object the service checks against
   the inputs that workflow declares. It may ask for `cpu_millicores` and `memory_mib` limits, the two that OCI
   runtimes and Kubernetes both take. A limit above the service's ceiling is refused, never lowered quietly.
6. Every request except the health checks goes through `Authenticator`, then `Authorizer`. The material asserts
   the principal it acts for in `:material/principal-id`; each adapter adds and checks its own keys.
   `Authenticator` answers `{:identity/caller :identity/tenant :identity/principal}`, and the tenant comes from
   that answer, never from the request. `Authorizer` answers
   `{:decision/allowed? :decision/reason :decision/policy-revision}` for an action on a run of one workflow: its
   tenant, its owner, and the workflow by id and version. Discovery lists the workflows the caller may submit. A
   submit the `Authorizer` denies gets the answer an unpublished workflow gets, and the `Authorizer` is asked
   before the catalog, so no caller learns that a workflow it may not run exists. A read the `Authorizer` denies
   gets the answer an unknown run id gets. A denial's reason stays on the server, in the service's refusal log;
   no answer carries it. The log records only refusals of what the caller asked for, so discovery's per-workflow
   checks add nothing to it. The reference adapter, for local use and tests, reads a static directory and trusts the
   caller id it is given. The signed reference adapter puts a check in front of it: each request carries its
   caller's HMAC-SHA256 signature of the request as the server received it, under a key the directory holds for
   that caller, and a timestamp within a configured skew. The principal id is signed in its lowercase hyphenated
   form. An unknown caller and a bad signature get one refusal. The signed form names no deployment, so each
   deployment needs its own keys. TLS terminates at the platform ingress. A policy
   revision is the `Authorizer`'s own label, opaque to miniforge: `PolicyRevision` in `caller-identity`, visible
   ASCII, 1 to 256 characters, such as a content hash, a bundle version or an etag. Approvals and controls bind to
   it as given. A candidate hash, by contrast, is miniforge's own content hash.
7. Requests are closed. An unknown field, including any field that names a tenant, role, scope, grant, entitlement,
   approval or acceptance, gets 400 before anything acts on the request. A body is one I-JSON value (RFC 7493): no
   repeated key, and no unpaired surrogate, noncharacter or raw control character in a string. Numbers keep every
   digit; one beyond a double's range is refused. The service never writes a ratio, which JSON cannot hold.
8. Every request body, submit and control alike, names its revision in `api_version`. A revision the service
   does not accept gets 422; that check comes before the shape check, so an older service answers a body written
   to a later revision with an unsupported version, not with an unknown field.
9. Responses are closed on the server: a record that does not match its schema is never sent. Clients must ignore
   response fields they do not know and treat an unknown enum value as unknown, not as an error.
10. Idempotency: a submit's request hash is the content hash of its decoded EDN value, tagged with the request
    kind. Every number in it takes one exact form first, so `2`, `2.0` and `20e-1` hash alike. The same key with the
    same hash returns the same run; with another hash it gets 409 and nothing starts.
11. Errors share one body, `{"error": <code>, "message": <text>}`, whose codes are a closed list in
    `job-contract`.
12. `GET /v1/schemas/{name}` serves each body's JSON Schema document (draft-07), and `GET /v1` lists the SHA-256 of
    each document's text. A document states a body's shape only. What the contract checks with a function, such
    as which payload fields a control kind takes, that an event's state belongs to its dimension, that a number is
    finite or that text is not blank, is checked on the server alone.
13. Events are read in pages after a cursor `<position>.<history_hash>`: how many events the reader has read, and
    the run's history hash after them. Clients pass it back as given. A cursor whose hash is not the run's at its
    position is `cursor_diverged`, and the reader starts again. Each page reads and hashes the run's whole
    history, so reading n events in pages of p costs O(n²/p).
14. A job record's state values, confirmed by the run model in the `job-run` component: execution (`admitted`,
    `running`, `completed`, `failed`, `cancelled`), environment (`none`, `acquiring`, `ready`, `releasing`,
    `released`, `uncertain`), domain (`none`, `candidate`, `validated`, `accepted`, `published`, `rejected`),
    delivery (`none`, `pending`, `delivered`, `failed`) and control (`queued`, `applied`, `verified`, `refused`).
    Each is an fsm machine in `job-run`'s `model.edn`, loaded only if its states equal job-contract's `run-states`.

## Versioning and deprecation

1. `api_version` is `MAJOR.MINOR`; `1.0` is the first. The path carries the major version.
2. A minor revision is additive only: new optional request fields, new response fields, new enum values in
   responses, new endpoints. The service accepts every minor revision of its major version that it has shipped.
3. Anything else is a new major version under a new path prefix, served beside the old one.
4. Proposed for the first stable version: a deprecated major version stays served for at least six months after
   the release that announces it. Its responses carry `Deprecation` and `Sunset` headers, and `GET /v1` lists the
   revisions still accepted.
5. The fictional client planned for `projects/job-client-example` is the reference client; it uses only this
   contract.

## Workflow input declarations

In the service composition, `:input-shapes` maps published workflow references to Malli object schemas.
Schema properties use string keys, matching the decoded JSON object. Discovery generates `input_schema`
from each declaration. The service checks inputs before saving an admission. A workflow without a declared
shape continues to accept a JSON object.

## Consequences

1. Internal EDN shapes can change freely behind the projection; wire names cannot.
2. Every new field is weighed as a permanent commitment, which keeps the surface small.
3. A request hash depends on the hashed form, so `job-contract` pins it in a test; changing it breaks retries of
   jobs admitted before the change.

## Alternatives considered

1. Class 2 (first-party): rejected, because the callers are third-party applications with their own release cycle.
2. OIDC or JWT caller tokens in miniforge: deferred. They need a JOSE library, a JWKS source and key rotation; an
   `Authenticator` adapter can take them later without changing this contract.
3. Caller-defined job profiles with repository, tool and limit entitlements: rejected. Entitlements are policy
   data, which belongs behind `Authorizer`, and a published workflow already defines what a run does.
