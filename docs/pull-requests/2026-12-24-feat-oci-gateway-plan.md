<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the model gateway's launch plan

## Overview

Adds the OCI executor's model gateway plan as data (N11-delta-2 §5.8.1, §5.8.3, §5.8.4): which credential a
governed launch's gateway serves and its upstream, or the refusal before anything is created; the run's token;
the capsule's env; and the sidecar's configuration, `run` argv and secret delivery. The launch plan gives a
gateway capsule the token and the gateway's URL in place of any credential. The sidecar
lifecycle that runs this plan comes in the next PR.

## Motivation

A governed capsule's agent CLI must not hold the provider key (operator decision, 2026-12-24). The gateway
sidecar holds it, and the capsule holds a run-scoped token. This PR is the executor's side of that exchange
before any container exists, so every refusal happens with nothing to clean up.

## Changes in Detail

1. `oci_cli/gateway.clj`, new:
   1. `resolve-gateway`: the served credential from the launch env under a trusted plan, else miniforge's env.
      It refuses, naming the backend and variable and never the value: no `:gateway` declaration, only another
      of the backend's credentials set, no value, a value outside §5.4's character set, a value under 16 bytes
      (`:egress/credential-too-short`), and an upstream override that is not a URI with the `https` scheme, in
      any case, and a host, or that has a query or fragment, empty ones included, since the relay appends each
      request's path and query to it. The value is held only as a function of no arguments, so a printed result
      shows none of it.
   2. `new-token`: 32 bytes from `SecureRandom` as unpadded base64url, 43 characters.
   3. `capsule-env`: the backend's base-URL variable naming the sidecar, and its token variable.
   4. `sidecar-run-args`: `run -d --pull=never` by image id, the attempt label, the gateway network only, the
      capsule's hardening flags, `--read-only-tmpfs=false` so the runtime adds no writable `/tmp`, `/var/tmp` or
      `/dev/shm`, one tmpfs for the secret (mode 0700, owned by the container user, `noexec`, `nosuid`, `nodev`,
      1 MiB), the program directory read-only, no env, and `--http-proxy=false`.
   5. `deliver-args` and `secret-bytes`: the secret goes on stdin to `exec -i`, written owner-only and renamed
      into place, so the argv holds only paths. It is printed with fixed printer bindings, so a caller's
      `*print-level*` or `*print-length*` cannot truncate it.
   6. `gateway-config`: the non-secret configuration the gateway reads (declaration, upstream, drain time, port,
      body and event bounds, secret path and wait). The wait is the declaration's `:secret-wait-ms`, else
      `default-secret-wait-ms`, 30000. The drain time is the declaration's `:drain-ms`, else
      `default-drain-ms`, 5000 (`drain-ms`): the gateway program does not start without a positive one.
   7. `ready?` and `evidence`: the gateway's ready line, and its request lines in its stdout, those with a
      `:route`. Neither the ready line nor the drained line is a request line.
2. `oci_cli/launch.clj`: a launch carrying `:model-gateway/credential-names` keeps no credential name at any
   trust level, blanks one the image's ENV sets, and sets `:model-gateway/capsule-env` last. `NO_PROXY` and
   `no_proxy` keep the value the capsule would otherwise have and gain `:model-gateway/no-proxy`, the gateway's
   names, so a proxy variable in the capsule does not divert its gateway traffic (§5.8.3 item 5). Without a plan
   value the base is the image's ENV value and `:model-gateway/runtime-no-proxy`, the runtime CLI's own
   `NO_PROXY` and `no_proxy`: a local Podman passes its proxy variables into the capsule, and an env file entry
   replaces them, so the gateway names alone would drop the operator's bypass list. An untrusted plan blanks
   them first.
   `security-gate-check` refuses a gateway launch at any trust level when the image's ENV cannot be read, since
   a served credential the ENV sets must be blanked. It also refuses, at every trust level, a launch whose capsule
   would hold one of env-config's `:model-gateway/provider-env` variables non-blank, from the launch env, a
   passed-through variable or the image's ENV, with `:egress/provider-mode-unsupported` naming it
   (`env/provider-variable`, N11-delta-2 §5.8.1, EG.48). Each takes the agent CLI off the gateway.
3. `oci_cli/env.clj`: `merge-no-proxy`.
4. `runtime/registry.edn`: Podman's `:no-host-proxy-env`, `:no-runtime-tmpfs` and `:private-tmpfs-options`,
   measured on Podman 5.8.3.
5. `runtime/messages/en-US.edn`: the refusal messages.
6. `llm/backends.edn` and `backend_schema.clj`: the `:claude` gateway declares `:secret-wait-ms 30000` and
   `:drain-ms 5000`, and the `Gateway` schema takes `:secret-wait-ms` as an optional positive integer, as it
   takes `:drain-ms`, so the load refuses a bad value.
7. `specs/normative/N11-delta-2-egress-control.md`: §5.8.1's table gains `:secret-wait-ms`, gives `:drain-ms`'s
   fallback, and its override rule
   refuses a query or fragment; §5.8.4 item 3 says the gateway waits up to `:secret-wait-ms` for its secret.
   Annex A: the model gateway bullet names `gateway.clj`'s functions and says nothing but their tests calls them;
   the agent credentials bullet records the launch plan's `:model-gateway/*` handling and its refusals, which
   nothing sets yet; the registry bullet records the sidecar's Podman flags. It records `gateway-config`'s drain
   time, that `load-backend-data` validates the declaration as the file loads and nothing but tests uses its
   values, and the declaration's `:drain-ms`.

## Testing Plan

1. `gateway-test`: token form and uniqueness; the sidecar argv's hardening, single tmpfs and single bind, no
   env and no secret; the whole delivery command, with `umask 077`, the temp file in the tmpfs and the rename into
   place; readiness and evidence from stdout; every refusal, naming the variable
   and not printing the value; the launch env counting only under a trusted plan; an `https` override replacing
   the upstream; the capsule env; the launch plan at each trust level holding the token, the URL and a blanked
   image credential, with `NO_PROXY` and `no_proxy` merged; `merge-no-proxy` keeping existing entries in order;
   hostless, malformed and plain-http overrides refused, and overrides with a query, a fragment, an empty query
   or an empty fragment refused, and an uppercase `HTTPS` scheme accepted; the drained line left out of the
   evidence; a declared `:secret-wait-ms` and a declared `:drain-ms` each carried into the gateway's configuration,
   and the fallback without one; the
   secret read back whole under `*print-level* 0` and `*print-length* 1`; a gateway launch whose image ENV cannot be
   read refused at the trusted and privileged levels; a provider selector refused from the image's ENV at each
   trust level, from a passed-through variable and from the launch env, and a blank one, or one the launch
   blanks over the image's value, let through; the runtime's `NO_PROXY` and `no_proxy` kept and merged with the
   image's at the trusted levels and dropped under an untrusted plan.
2. `backends-schema-test`: a `:drain-ms` that is not a number refused at its path.
3. `gateway-config-integration-test` (projects/miniforge/test): the config built from the packaged `:claude`
   declaration, read back from its EDN text, passes the gateway program's startup check (`config-problem`), as do
   the config with a declared `:drain-ms` of 12500, which it holds, and the config without one, which holds the
   fallback.
4. Podman behavior behind the registry flags was checked by hand on Podman 5.8.3: with `--read-only` alone,
   `/tmp`, `/var/tmp` and `/dev/shm` are writable; with `--read-only-tmpfs=false` none is; the secret tmpfs
   with these options is mode 0700, owned by uid 1000, refuses execution, and holds no more than 1 MiB.
5. Measured on Podman 5.8.3 in the Podman machine, as a local Podman: proxy variables in Podman's own
   environment reach the container, and an `--env-file` or `-e` `NO_PROXY` replaces the inherited one. The
   macOS remote client passes none of its own.

## Deployment Plan

No runtime change: nothing passes `:model-gateway/*` keys to a launch yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec.
2. #3316, merged — isolated networks, which the sidecar lifecycle uses.
3. #3311 — `backends.edn` `:gateway` declarations, which `resolve-gateway` reads in the next PR.
4. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.
5. #3359, merged — put Annex A on main; each gateway PR updates it for what it adds.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
