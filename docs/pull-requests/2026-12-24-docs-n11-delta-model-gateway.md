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
      answered with `204`; every `HEAD` route is local and every local response is `204`. OAuth, Codex, a missing
      value, a value under 16 bytes and an `http` upstream fail closed. So does a capsule env that sets one of
      the backend's `:provider-env` variables, which make the CLI ignore the base URL and call another provider.
   3. §5.8.2: the topology per network profile, with a table comparing each profile's reach on `main` today
      with its reach behind the gateway. A governed launch with no profile runs under `:standard`. `:standard`
      keeps today's egress: the capsule stays on the default network and also joins a per-capsule
      `isolate=strict` gateway network, which the sidecar alone shares with it, so only the model credential
      moves. The open-egress warning, which no code emits today, is required for every governed capsule with
      unrestricted egress. `:restricted` composes with §2.1: the capsule is on an internal network with the
      gateway (and the egress proxy once it is built), and the gateway also joins its own outbound network and
      binds only its internal address. `:none` is refused with `:egress/gateway-needs-network` before anything
      exists, and `:full` with `:egress/profile-forbidden`. The gateway's route is a scoped exception to
      EG.1–EG.3: it belongs to the sidecar, which dials only its upstream. Records the Podman measurements
      behind each choice, including Podman's exit-125 refusal of a named network with `--network=none` and a
      netavark bridge-name reuse that leaves a new network without egress, which the executor avoids by naming
      its bridges. The gateway network's default route gets a higher metric (Podman `--opt metric=200`), so the
      capsule's default route stays on the default network.
   4. §5.8.3–§5.8.4: a 256-bit token per acquisition, never logged; `NO_PROXY` and `no_proxy` merged to include the
      gateway, so a proxy variable in the capsule does not divert its gateway traffic; the value and token reach the
      sidecar on stdin into a capped `noexec` owner-only tmpfs only, never argv, env or an env file, which `inspect`
      would show. The sidecar has no other writable path: Podman's `--read-only` adds writable `/tmp`, `/var/tmp` and
      `/dev/shm` unless `--read-only-tmpfs=false` is given, and the gateway runs without them. The sidecar's `run`
      argv passes the capsule's security gate and eight gateway rules (no privilege, hardening flags, one read-only
      host mount and the one tmpfs, the profile's networks only, no published port, the built image id with
      `--pull=never`, no env, no secret in argv) before any network or container exists.
   5. §5.8.5–§5.8.8: request checks (exact bearer token, other auth headers empty, routes, `Upgrade`), with a
      declared `:local` route such as Claude Code's credential-less `HEAD /api/hello` answered before them and never
      forwarded; header handling, why §5.3 item 4's first case does not apply, upstream rules, and redaction scope
      (exact in bodies and header values, ASCII case-insensitive in header names, which HTTP/2 lowercases).
      Responses: server-sent events stream; every other response is read to its end and sent with the gateway's own
      `Content-Length` or refused with `502`, because http-kit cannot abort a body once its headers are out. A stream
      is forwarded in whole events of up to 1 MiB; a cut stream, or one that ends cleanly inside an event, drops the
      partial event and ends with the backend's `:stream-interrupted` event, declared as data and serialized by the
      gateway as JSON, so no message can break the frame. A failure inside the gateway ends an open stream the same
      way, and gets `502` before the headers. A relayed `204` or `304` and a `:local` `204` get no body and no
      `Content-Length`, and a `304` keeps its validators (RFC 9110 §8.6). No `HEAD` is relayed; a refusal to `HEAD`
      has no body but carries the server library's `Content-Length` (§5.8.11 item 9). The upstream has a response
      timeout for its headers, and a capsule that disconnects ends the upstream wait and records `client-closed`.
   6. §5.8.9–§5.8.11: lifecycle and label-checked reverse removal with the attempt UUID as ownership id, taken
      only from the acquisition's record (with none, release removes nothing and names what it found); evidence
      lines that name only the matched route or a fixed placeholder, with requests the HTTP decoder refuses
      (a token-valued method among them) leaving no line and no output; and known limits (any capsule process can
      use the token, no spend limit, sidecar cost, open egress under `:standard`, `:restricted` reaching only
      the gateway, library limits).
   7. §6.3: gateway credentials need no CA. §7.1: adds `path-not-allowed`, `upstream-interrupted`,
      `response-too-large`, `upstream-unavailable` and `gateway-error`, and the gateway's case of
      `credential-not-issued`. §8.1–§8.2: adds `:network-modes/isolated`, advertised by Podman only and held
      only where every live fact its registry qualification lists matches the one measured setup (rootful,
      netavark 1.17.2, Fedora CoreOS 44, its kernel, a Podman release 5.8.3 or later; prereleases refused),
      else `:egress/runtime-unqualified`. The facts `info` cannot read (netavark's firewall driver, firewalld,
      other host rules) are named as a gap the qualification cannot check.
   8. §8.3: the gateway image `docker.io/miniforge/task-gateway:latest`, built locally from the pinned
      eclipse-temurin 21 JDK digest plus babashka 1.13.231 checked against pinned sha256 values. The sidecar
      runs only the id the executor's own `--iidfile` build produced, never an image found by name. Records the
      Java source, JVM Clojure, Node and capsule-image babashka alternatives with their measurements. The
      gateway's unit tests run under every supported babashka and the JVM; TO 30's wire framing runs against
      the gateway on the image's babashka 1.13.231, the only one that serves capsule traffic.
   9. §9: proposed `:evidence/model-gateway`. Conformance N11D2.EG.32–EG.48 and Test Obligations 27–46.
      Annex A and Open Questions updated.
2. `specs/SPEC_INDEX.md`: 0.34.0-draft, summary bullet and version history.

## Testing Plan

1. `markdownlint -c .markdownlint.jsonc` on both changed files: clean.
2. Factual claims checked against the repo and against measurements on this machine (Podman 5.8.2 client,
   5.8.3 server, rootful, netavark):
   1. Multi-network attach, container-name DNS, and the resolver behavior of internal networks.
   2. `isolate=true` versus `isolate=strict` reachability, and a capsule on an `--internal` network with a
      sidecar on that network and an `isolate=strict` one.
   3. Podman's refusal of `--network <name>` with `--network=none` (exit 125), the reach of a capsule on the
      default network plus a gateway network, and the bridge-name reuse after an `--internal` network.
   4. Two default routes of equal metric on a container with a second routed network, by `run` or by
      `network connect`, and the default network's route winning once the second network has metric 200.
   5. babashka 1.13.231 in the clojure task image: http-kit streaming and reason phrases, joined duplicate
      headers, one listener, verified TLS, ready time and memory. Its aarch64 build is glibc-linked and fails on
      alpine.
   6. Release asset names and sha256 values from babashka's release metadata.
   7. The gateway's ready time and memory, measured with the gateway program on the gateway image.
   8. http-kit's headers for `204`, `304` and `HEAD` responses, as Ring maps and through a channel, read with
      curl on babashka 1.12.217 on the host and 1.13.231 in the gateway image.
   9. The `:provider-env` list, read from the provider function and the provider variable list in the
      sha256-verified Claude Code 2.1.332 linux-arm64-musl build, the task image's pin; 2.1.318 and 2.1.336 have
      the same seven variables.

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
