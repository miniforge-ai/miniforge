<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs: define attested workflow identity

## Overview

Original base: `main` at `04e700eb5a5b43f306ffcf401413ee36be118007`.
After the #2911 clarification, the issuer defaults fresh runs to governed mode. A local run requires an
explicit, permitted request and a signed local claim. Verification rejects a missing mode.
This proposal changes specifications and test vectors only. It has no dependency on merging #2847 first.

## Motivation

Issue #2848 exposes execution mode as mutable resume configuration. Main already
persists `:execution/mode` in machine snapshots. Resume omits it and runner preparation overwrites it.
The product owner directed on 2026-12-12 that mode and other admission constraints be signed claims of the run.
N1 defines the shared contract. Each consuming spec defines its own obligations.

## Review findings

- In `resume-workflow`, pinning happens before verification and rewind may drop the snapshot.
  Verify the original identity and generation before either path. Never infer mode from the trimmed pipeline.
- `resume-argv` supplies a run ID and correlation ID. Keep the signed subject stable and authorize each
  ownership change. Terminal recovery creates a distinct subject with a link to the original.
- `build-initial-context` defaults omitted mode to local even on restore. Resolve the mode once at admission,
  then compare every resume assertion to the protected identity before creating a client.
- A valid old manifest can outlive a newer one. Check the protected committed generation and reconcile
  uncertain effects before resuming. A rollback of both stores must be detectable by the trusted authority.
- Bundle timestamps precede record authentication. The final seal includes the authenticated binding.

## Changes in Detail

- N1 §2.34 defines `WorkflowRunIdentity`, canonical signing, attempt/fence identity and `RunBinding`.
- N2 and the checkpoint delta enforce immutable claims, authenticated state and fresh authority on recovery.
- N3 and N6 define authenticated event, checkpoint, artifact and evidence joins; N4/N5 define authorization and refusal.
- N8, N10 and N11 bind full stop, effects and substrate selection to the same identity. The index records scope.

The schema and signing profile are proposed implementation decisions. Preserve existing UUIDs, canonical encoding
and Ariadne grant/transaction components. HMAC is internal to a protected controller; independent verifiers need a
separately approved trust profile. Legacy unsigned history is not proof of local mode. `--force` never changes a claim.

## Implementation fan-out (informative)

| Slice | Owner surface | Dependency | Acceptance evidence |
|-------|---------------|------------|---------------------|
| 0. Immediate containment | #2848, #2847 | None | Governed and ambiguous resumes refused before execution; positively identified local continues under the interim contract; flags checked. |
| A. Identity kernel | runtime-signing, new workflow-identity interface | Spec | Closed schemas, frozen vectors, create-only issuance, wrong issuer/key and tampering denied. |
| B. Trusted authority/attempts | execution-grant, run authority storage | A contract | Protected keys/state, monotonic ownership, restart/full-stop and stale generation refusal. |
| C. Admission adapters | workflow runner, CLI, job-run/job service, chain/DAG | A/B | One logical run identity, separate attempt, no pre-admission workload effects; nested constraints. |
| D. Recovery | workflow-resume, checkpoint store, operator launcher | A/B | Authenticated generation, all resume/rewind/auto paths, root discovery, legacy refusal. |
| E. Event and evidence bindings | event-stream, evidence-bundle, artifact store | A | Golden wire/EDN vectors, redaction and tamper tests, historical replay, correct attempt joins. |
| F. Effect authorization | decision envelope, execution-grant, effect-transaction | A/B | No cross-run/old-attempt grant reuse; current scope, fence and policy checked at dispatch. |
| G. Capsule enforcement | workflow runner, task executors, llm | A/B/C | No host fallback, actual provider/agent process checks for all supported substrates. |
| H. Qualification | integration and packaged CLI suites | C–G | Cross-process restart, native provider isolation, fault injection, mutation tests and gate settlement. |

A's interface and golden vectors are the synchronization point. B, D, E and F can work against that contract
in parallel; C/G integrate the shared admission boundary. Avoid independent identity schemas or signing keys.
Ship the #2848 refusal fix independently. Containment alone does not establish attested identity.

## Testing Plan

Read [the fixture](../../specs/examples/workflow-run-identity-v1.edn) as EDN. Use its public test key.
The unsigned identity encodes to 1,660 bytes. Verify SHA-256 and HMAC over those same bytes. For the event,
omit the binding to recompute its content digest, then omit only the signature to verify the binding tag.
Compare the event and binding to the expected run, attempt, generation, record kind and ID.

| Mutation or circumstance | Expected result |
|---|---|
| Reorder the claims or allowed runtime set | Same canonical bytes, digest and tag |
| Replace governed/capsule with local/host or remove any required claim | Reject identity |
| Substitute the event message without changing its binding | Reject content digest |
| Change generation 2 to 3 inside the binding | Reject binding tag |
| Present the unchanged receipt after generation 3 owns the run | Valid historical receipt, no live authority |
| Restore a previously valid manifest over the latest one | Reject ordinary resume |
| Lose authority storage after full stop | Deny continuation and replacement issuance |

The fixture tests encoding and authentication. Qualification still requires protected storage, live policy,
crash recovery and provider tests.

## Deployment Plan

No runtime switch in the spec change. Before claiming conformance, stage read support and trusted issuance,
then enforce verification and cut over all entry/dispatch/recovery paths. Keep historical audit readback.
Missing or unverified authority remains denied. Partial enforcement is not attested conformance.

## Related Issues/PRs

- #2848: resume execution-mode persistence and refusal.
- #2847: host CLI refusal in governed runs.
- #2528: irreversible full-stop containment and fresh recovery.
- #2529: protected authority directory foundation.

## Checklist

- [x] Product direction captured; normative owners selected.
- [x] Adversarial and standards review of proposed normative contracts.
- [x] Cross-check the v1 identity against an independent encoder and the runtime signer.
- [ ] CI on the submitted revision.
- [ ] Comment cycle settled before merge.
- [ ] Implementation and conformance qualification in subsequent PRs.
