<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): sign grants at issue; refuse unsigned grants at effect commit

PR #2270.

## Overview

Grants are signed by the runtime key when issued or delegated, and effect commit refuses a grant whose signature does
not verify. Stacked on #2269 (runtime-signing component); retarget to `main` after it merges.

## Motivation

A grant record was trusted on its contents. A grant written into the grant store by hand, or one whose expiry, scope or
ceilings were edited after issue, authorized an effect exactly like one the runtime issued.

## Changes in Detail

1. `ExecutionGrant` gains optional `:grant/signature` (64 hex).
2. Every grant the runtime produces is signed: HMAC-SHA256 under the runtime key over the grant's issued fields. The
  signing sites are `interface/issue`, `interface/delegate`, and `issuance/issue`, which is the path behind
  `issue-for-effect` (`boundary/issuance.clj`). `issue-for-effect` is the production issuer for merge
  (`pr-lifecycle/merge_authority`), deploy (`phase-deployment/deploy_authority`), OPSV PR creation
  (`phase-opsv/pr_authority`) and the OPSV Kubernetes experiment and recovery effects
  (`phase-opsv/boundary/kubernetes_forward_authority`). Revocation fields are outside the signature because the store
  records revocation as a separate marker after issue; a revoked grant still verifies as the grant the runtime issued.
  A runtime key that cannot load fails issuance with its anomaly. The signed timestamps are converted to Instants
  first, so a `java.sql.Date` or `java.sql.Time` timestamp signs, and a grant verifies after the store reads its
  timestamps back as Instants. A scope value the encoder cannot represent (a character, an arbitrary object, a lone
  surrogate) makes issue and delegate return an `:invalid-input` anomaly instead of throwing.
3. `grant/signed?` verifies a grant against the runtime key; false when the key cannot load.
4. `grant/delegate` refuses a parent the runtime did not sign, so a forged parent cannot get a signed child.
5. `effect-transaction/authorization/evaluate` checks the signature after the grant id and class match and before
  scope and ceilings. Every commit path reaches it through `commit/commit-record!`: `commit!` (caller-supplied grant)
  and both arities of `commit-current!` (runtime grant lookup). An unsigned or altered grant is denied with outcome
  `:unsigned`, and the record goes to `:failed` without running the effect. Records committed with
  `:authority/unenforced` (release effects) carry no grant and are not checked, as before.
6. runtime-signing joins the projects that include execution-grant (miniforge, miniforge-core, miniforge-tui,
  data-foundry, agent-environments), the `bb miniforge` task classpath, and the conformance alias.

Known limits:

1. Deleting a grant's revocation marker file is not detected by the signature; the grant reads as live again.
  Detecting that needs an append-only or signed revocation record.
2. The signature is checked at effect commit only. Other places that call `grant/authorize` do not check it:
  agent-environment and agent-worker admission, and the checks merge, deploy and OPSV authority run before they
  propose the effect.

## Testing Plan

1. `effect-transaction/signed_grant_test`: a grant with its signature removed, with its expiry extended after issue, or
  with a foreign signature never runs the effect and records `:failed`; a runtime-signed grant commits. Fails without
  the check in `authorization/evaluate` (6 failures): the effect runs.
2. `execution-grant/signature_test`: issued grants are signed; a changed scope or a removed signature does not verify;
  revocation keeps the signature valid; a delegated child gets its own signature; an unsigned parent is not delegated
  from; grants from `issue-for-effect` are signed for a merge request and for the OPSV experiment profile
  (trial-apply, start-load). The last test fails with 3 failures when `issuance/issue` does not sign. A
  `java.util.Date`, `java.sql.Date` or `java.sql.Time` timestamp issues and delegates grants that verify after a store
  round trip (6 failures without the Instant conversion). A scope holding a character, an object or a lone surrogate
  returns `:invalid-input` from issue and delegate (6 errors without the catch).
3. Ran locally: every test namespace in execution-grant, effect-transaction, opsv-actuation, phase-opsv,
  phase-deployment, decision-envelope, runtime-signing, and pr-lifecycle's merge tests: 803 tests, 0 failures. The
  miniforge project's execution-grant and phase-opsv integration tests: 390 tests, 0 failures. `opsv-provider-test` with
  the agent-environment and agent-worker component tests: 206 tests, 0 failures. Pre-commit graalvm suite passes
  (execution-grant loads runtime-signing under bb). After the review fixes, execution-grant's suite: 96 tests, 752
  assertions, 0 failures.

## Deployment Plan

The first grant issued creates `<miniforge-home>/keys/runtime-signing.key` (owner-only). Grants issued before this
change carry no signature and are refused at commit; policy-issued grants expire within 30 minutes. Test runs also
create the key under the home directory in use.

## Related Issues/PRs

Stacked on #2269. Envelope signing follows.

## Checklist

- [x] Regression test fails on main
- [x] Commits under 200 reportable lines; PR under 600
- [x] Runs under babashka
- [x] PR doc: `docs/pull-requests/2026-10-30-feat-signed-grants.md` (rule 721)
