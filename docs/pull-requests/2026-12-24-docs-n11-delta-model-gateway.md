<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(specs): N11-delta-2 §5.8 model gateway

## Overview

Adds §5.8 to N11-delta-2: a per-capsule model gateway that gives a governed capsule's agent CLI a run-scoped
token instead of the provider credential. The credential stays in a babashka sidecar on an isolated
per-capsule network. Documentation only; no code changes.

## Motivation

PR #3265 runs a governed run's agent CLI inside its OCI capsule. No provider credential reaches the capsule, so
the CLI cannot authenticate. On 2026-12-24 the operator chose a run-scoped gateway token over copying the key
into the capsule. This follows their 2026-11-08 rule in N11-delta-2: every credential that reaches a capsule is
swapped for an opaque token, and the value stays outside. The hosted worker already works this way
(`governed-codex`, `MINIFORGE_MODEL_TOKEN`).

## Changes in Detail

1. `specs/normative/N11-delta-2-egress-control.md`, draft 0.2.0:
   1. §0 points to §5.8, and the header records the 2026-12-24 decision.
   2. §5.8.1: the `:gateway` declaration in `backends.edn`, with credential, token and base-URL variables,
      upstream, client and credential headers, auth headers and routes. `HEAD /api/hello` is a local route
      answered with `204`. OAuth, Codex, a missing value and an `http` upstream fail closed.
   3. §5.8.2: the interim topology. One `isolate=strict` network per capsule; the capsule and the sidecar
      attach to it alone, and the gateway listens on one port. The capsule's egress stays open and the warning
      stays. Records the Podman measurements that ruled out internal-plus-default networks and `isolate=true`.
   4. §5.8.3–§5.8.4: a 256-bit token per acquisition, never logged; the value and token reach the sidecar on
      stdin into tmpfs only, never argv, env or an env file, which `inspect` would show.
   5. §5.8.5–§5.8.8: request checks (exact bearer token, other auth headers empty, routes, `Upgrade`), header
      handling, why §5.3 item 4's first case does not apply, upstream rules, and redaction scope. Responses:
      server-sent events stream; every other response is read to its end and sent with the gateway's own
      `Content-Length` or refused with `502`, because http-kit cannot abort a body once its headers are out. A
      cut stream ends with a declared `:stream-interrupted` event.
   6. §5.8.9–§5.8.11: lifecycle and label-checked reverse removal with the attempt UUID as ownership id,
      evidence lines, and known limits (any capsule process can use the token, no spend limit, sidecar cost,
      open egress, library limits).
   7. §6.3: gateway credentials need no CA. §7.1: adds `path-not-allowed`, `upstream-interrupted`,
      `response-too-large`, `upstream-unavailable` and `gateway-error`, and the gateway's case of
      `credential-not-issued`. §8.1–§8.2: adds
      `:network-modes/isolated`, advertised by Podman only.
   8. §8.3: the gateway image `docker.io/miniforge/task-gateway:latest`, built locally from the pinned
      eclipse-temurin 21 JDK digest plus babashka 1.13.231 checked against pinned sha256 values. Records the
      Java source, JVM Clojure, Node and capsule-image babashka alternatives with their measurements.
   9. §9: proposed `:evidence/model-gateway`. Conformance N11D2.EG.32–EG.37 and Test Obligations 27–36.
      Annex A and Open Questions updated.
2. `specs/SPEC_INDEX.md`: 0.34.0-draft, summary bullet and version history.

## Testing Plan

1. `markdownlint -c .markdownlint.jsonc` on both changed files: clean.
2. Factual claims checked against the repo and against measurements on this machine (Podman 5.8.2 client,
   5.8.3 server, rootful, netavark):
   1. Multi-network attach, container-name DNS, and the resolver behavior of internal networks.
   2. `isolate=true` versus `isolate=strict` reachability.
   3. babashka 1.13.231 in the clojure task image: http-kit streaming and reason phrases, joined duplicate
      headers, one listener, verified TLS, ready time and memory. Its aarch64 build is glibc-linked and fails on
      alpine.
   4. Release asset names and sha256 values from babashka's release metadata.

## Deployment Plan

None. The spec governs the implementation PRs that follow: the gateway program and its tests, `backends.edn`
declarations, the executor's network lifecycle, and the gateway image and sidecar launch.

## Related Issues/PRs

1. #3265 — runs the agent CLI in the capsule; review thread 5040923173 found the missing credential.
2. N11-delta-2 draft 0.1.0 (2026-11-08 decision).

## Checklist

- [x] Spec header, version and date updated
- [x] Conformance IDs and test obligations added
- [x] Indexed in `SPEC_INDEX.md`
- [x] Annex A claims checked against the code
- [ ] Every Copilot finding fixed or answered
