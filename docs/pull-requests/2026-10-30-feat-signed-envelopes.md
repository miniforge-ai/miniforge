<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(effect-transaction): sign allowing envelopes at mint; refuse unsigned envelopes at commit

PR #2275.

## Overview

The decision envelope that allows an effect is signed by the runtime key when it is minted for that effect, kept on the
durable proposal, and verified at commit. Stacked on #2270 (signed grants) and #2269 (runtime-signing); retarget as
those merge.

## Motivation

An effect record held only the envelope id. A record written outside the runtime could name any envelope id, and commit
never looked at the envelope, so the record did not show that the runtime ever decided to allow the effect.

## Changes in Detail

1. `DecisionEnvelope` gains optional `:envelope/signature` (64 hex). Envelopes that do not authorize an effect (phase
  gates) stay unsigned and valid.
2. effect-transaction `sign-envelope` signs an envelope with the runtime key; when the key cannot load, the envelope
  stays unsigned and commit refuses it. `envelope-signed?` verifies one.
3. `propose!` takes `:envelope` and keeps it on the record as `:effect/envelope`. The codec writes its `:envelope/at` as
  ISO text, like the record's own timestamps; a nested `Instant` was written as `#object[...]` and the record did not
  read back.
4. `propose!` also signs the record's binding (`:effect/signature` over effect id, class, grant id, envelope id,
  envelope and proposal), so a signed envelope copied into another record, or a proposal changed in the store after it
  was recorded (a swapped deploy YAML), does not commit.
5. Commit refuses with `:failed`, outcome `:envelope-unsigned`, when the proposal's envelope is missing, names another
  id than `:effect/envelope-id`, does not allow, or does not verify, or when the binding does not verify. The check is
  in `authorization/evaluate`, right after the grant signature check, so every commit path runs it: `commit!` and both
  arities of `commit-current!`. Release effects committed with `:authority/unenforced` are not checked, as before.
6. Mint sites, each signing the envelope it returns: merge (`pr-lifecycle/merge_authority`) and deploy
  (`phase-deployment/deploy_authority`) sign what `gate/decide` returns in `prepare`; OPSV signs in
  `phase-opsv/governance_evaluation/decision`, the one OPSV mint site on main, from which PR actuation
  (`governance/evaluate`), experiment preflight, recovery-plan admission and recovery-effect admission all take their
  envelope. Proposal sites pass that envelope to `propose!`: `merge_transaction/propose!`,
  `deploy_transaction/propose!`, `opsv-actuation/execution/propose!` (OPSV PR creation), and
  `phase-opsv/boundary/kubernetes_forward_transaction/execute!` (the OPSV Kubernetes effects main commits: load
  creation, load start, replica trial and baseline restoration).
7. `propose!` returns an `:invalid-input` anomaly, recording nothing, when the binding cannot be encoded losslessly (a
  char, a path, a lone surrogate, nesting past 64 levels), instead of throwing; merge and deploy then take their anomaly
  path and revoke the grant they issued.
8. `docs/architecture/rfc-ariadne-adoption.md` gains an implementation-status section: what "runtime-signed" means as
  built (one HMAC key, not public-key signatures), what is signed and where it is verified, which "attested" items
  remain targets, and the known limits, including that `:effect/state` and `:effect/observed` are outside the binding
  signature.

## Testing Plan

1. `signed_envelope_test`: a proposal with no envelope, an unsigned one, one naming another id, a signed refusing one,
  and one altered from deny to allow after signing all record `:failed` with outcome `envelope-unsigned` without running
  the effect; a record whose proposal is swapped, or whose envelope is replaced by another signed one, in the store
  after propose is refused the same way; a signed allowing envelope commits (positive control); a signed envelope with
  an `Instant` survives the store and still verifies; a proposal whose title is a char or a lone surrogate returns
  `:invalid-input` and records nothing.
2. Updated fixtures to propose with a signed allowing envelope: effect-transaction `fixtures/propose-merge!`,
  opsv-actuation `execution_fixtures/allowing-envelope`, the `opsv-provider-test` fixture CI runs explicitly, and in the
  miniforge project's integration tests `opsv_commit_fixtures/proposal` (shared by the load and replica provider
  fixtures) and `kubernetes_effect_record_fixtures/propose!`, which takes the audit fixture's actual decision.
  `phase-opsv/governance_test` asserts the minted envelope is signed;
  `kubernetes_baseline_restoration_execution_integration_test` asserts the committed record carries the signed
  decision (74 failures in that namespace without the `kubernetes_forward_transaction` change).
3. Ran locally: every test namespace in execution-grant, effect-transaction, opsv-actuation, phase-opsv,
  phase-deployment, decision-envelope, runtime-signing, and pr-lifecycle's merge tests: 808 tests, 0 failures. The
  miniforge project's execution-grant and phase-opsv integration tests: 390 tests, 0 failures. `opsv-provider-test`
  with the agent-environment and agent-worker component tests: 206 tests, 0 failures.

Note for review: four integration checks edit a stored record's grant id and proposal after propose (the `rebind!`
fixture with a changed payload): `check-rebound-cascade` (load cleanup), `check-rebound-payload` (load start and load
stop) and `check-rebound-count` (baseline restoration) provider tests. The binding check now refuses those records as
`envelope-unsigned` before dispatch, so the provider's canonical-intent check no longer runs in them. Their assertions
(not succeeded, no mutation) still hold. The `check-independent-pin` cases still stop at the issued-grant pin, as
before.

## Deployment Plan

Proposals written before this change carry no envelope and are refused at commit; their grants expire within 30 minutes.

## Related Issues/PRs

Stacked on #2270 and #2269.

## Checklist

- [x] Regression tests for each refusal case
- [x] Commits under 200 reportable lines; PR under 600
- [x] PR doc: `docs/pull-requests/2026-10-30-feat-signed-envelopes.md` (rule 721)
