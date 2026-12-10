<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(specs): N11-delta-2 capsule egress control

## Overview

Adds `specs/normative/N11-delta-2-egress-control.md`, a draft amendment to N11 and the N11 runtime-adapter
delta, and indexes it in `specs/SPEC_INDEX.md`. Spec only; no code changes.

## Motivation

A 2026-11-08 review of PAODO-Workspaces against miniforge found egress control the largest gap. Governed
capsules are hardened (`--cap-drop=ALL`, read-only root, no-new-privileges, non-root, memory and CPU caps). But
networking is either off or unrestricted, and the agent holds its own API key. The operator chose to adopt
PAODO's design where it goes further than miniforge's.

## Changes in Detail

1. **Profiles (§1).** `:restricted` becomes an exact-host allowlist; `:standard` adds a baseline list and is the
   governed default; `:full` is refused in governed mode. Only operator configuration sets the profile.
2. **Topology (§2).** One internal network and one proxy sidecar per capsule. No host reachability and no
   outside name resolution. Acquisition order, fail-closed cleanup, and substrate selection. Removal runs
   capsule, then sidecar, then network, on release and after a failed acquisition. It removes only resources
   labeled with the acquisition's ownership id, never one found by name alone, and never detaches a container
   from a network. Release succeeds only when none of its labeled resources remains: a labeled network with
   another container attached fails it with `:egress/network-in-use`. `N11D2.EG.17` and Test Obligation 8
   cover this.
3. **Allowlist (§3).** Sources are derived hosts, operator config, and baseline. Agent-produced artifacts
   cannot add entries. An empty list refuses everything. Checked before DNS, per request, with SNI matching on
   plain tunnels. The SNI check runs after `200 Connection Established`, so that refusal closes the tunnel
   rather than answering `403`.
4. **Destination guard (§4).** Checks the address dialed, covering private, loopback, CGNAT,
   link-local and embedded-IPv4 forms.
5. **Credentials (§5).** Every credential reaching the capsule becomes an opaque token. That covers env
   credentials, forge tokens, and `:scope :file` secrets whose file holds one value. The proxy substitutes only
   in declared auth headers on exact hosts and binds each request to its CONNECT host. It redacts values and
   built `Basic` envelopes from responses, holding back at most the longest of them minus one byte. A token can
   differ in length from the value it replaces, so every intercepted response with a body is sent chunked
   without `Content-Length`; a response with no body keeps its headers. `N11D2.EG.9` and Test Obligation 13
   cover this. The proxy also removes `Range` and `If-Range` from intercepted requests, refuses a `206` that
   arrives anyway, and removes digest fields such as `Content-Digest` and `Repr-Digest` from responses, since
   redaction breaks byte offsets and digests. `N11D2.EG.18` and Test Obligation 16 cover this.
   Signed-request credentials, and credential files it cannot substitute, are refused unless the operator lists
   them. A listed credential skips the token checks, and it may not share a host and auth header with a
   substituted one. A wrapper such as git's `Basic` header env entry is built from the token, not replaced.
   Self-refreshing credentials are always refused. `CLAUDE_CODE_OAUTH_TOKEN` is treated as a static bearer token.
6. **CA trust (§6).** A per-capsule CA generated in the sidecar, plus a combined bundle and per-backend trust
   declarations. Codex trust must be shown by test before Codex runs under the delta.
7. **Refusals (§7).** A `403` with a reason header when the connection can carry HTTP, and a closed tunnel for
   an SNI refusal. An undecodable response gets a `502` if its headers are not yet sent. Otherwise the
   connection closes before the final chunk. A `206` gets a `502` with `response-partial`. A table names the
   reason for each refusal, and every refusal is recorded. The agent context lists allowed hosts and says a
   refusal is final.
8. **Registry (§8).** Two new capabilities and `:flags` vectors, including the ownership label vectors; no
   `:runtime/kind` branches, no daemon API.
9. **Kubernetes (§10).** Proxy in its own pod, NetworkPolicy with an enforcement probe, no service-account
   token. NetworkPolicy leaves a pod's own node reachable, so a separate node-isolation control and a probe of
   the node's addresses are required too. Only the proxy pod may reach the operator's `:private-allow` CIDRs.
   Fail closed until implemented, and selection moves to the next substrate. The NetworkPolicies exist before
   the pods, and teardown deletes a policy only when no pod it selects remains, with no force delete. A pod
   that full stop force-deleted still counts as remaining until an operator records that its containers
   stopped. Teardown does not rely on namespace deletion, which sets no order among the objects it removes.
   `N11D2.EG.19` and Test Obligation 17 cover this.
10. **Annex A.** Current state at `21deea8fe` (main on 2026-12-09), including that the governed agent CLI still
    runs on the host.

## Testing Plan

Spec-only. The author checked Annex A and §11 against the code and N11 at `ea407dfc3`. An independent review
pass then found three Annex errors and several design holes, all fixed. The Annex errors were agent placement,
the proxy-variable merge order, and the credential-name keep list.

After merging main on 2026-12-09, every Annex A claim and every N11 and N11-delta section reference was checked
again against `21deea8fe`. The re-check corrected the Kubernetes inventory: the separate
`agent-environment-kubernetes` component now exists. It also corrected the forge-credential scope, the
`backends.edn` keys, the base-URL override source, the CLI `--sandbox` path, and the `--pids-limit` default.
The six Copilot findings on the first push are fixed in the spec, and Test Obligations 11–14 and EG.16 cover
them. The four on the second push are fixed too, covered by Test Obligations 13 and 15. The git wrapper finding
was checked against `git_credentials.clj` and `push_auth.clj`, which build the `Basic` header into
`GIT_CONFIG_VALUE_n`.

`bb fmt:md` and the commit budget run in the pre-commit hook. The delta's own Test Obligations bind the
implementation PRs.

## Deployment Plan

None. Implementation follows in separate PRs, one stratum each: registry capabilities and EDN config first,
then the proxy image, then executor lifecycle, then agent context.

## Related Issues/PRs

- N11 Annex A.2 already lists network policy enforcement as not implemented.
- N11 §4.4 full-stop containment can use the sidecar as its egress control (§2.3).
- The N13 rule-graph delivery delta PR also sets `SPEC_INDEX.md` to `0.30.0-draft`; whichever merges second
  takes the next version.

## Checklist

- [x] Spec file with header, metadata, conformance IDs, and test obligations
- [x] Indexed in `SPEC_INDEX.md`
- [x] Annex A claims checked against the code at `21deea8fe`
- [x] Every Copilot finding fixed in the spec
