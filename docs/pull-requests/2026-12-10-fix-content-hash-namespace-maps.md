<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(content-hash): pin *print-namespace-maps* to false

## Overview

PR #2760 pinned five printer vars in `content-hash` and left `*print-namespace-maps*` as an open decision. Under
true, a map whose keys all share one namespace prints `#:pr{:base "main", ...}`; under false it prints
`{:pr/base "main", ...}`. Babashka, clojure.main and the test runners bind it true on the calling thread. A JVM thread
started without conveyed bindings sees the root value, false. So one value had two digests, chosen by the thread
that computed it.

The operator decided on 2026-12-10: pin false, the value a server thread sees, unless the audit finds consequences
that are not obvious. This PR pins it in `core/pinned-pr-str`, which prints both the hashed text and the
`canonical-compare` fallback. The audit below found such consequences; see "Stored digests that stop verifying".

API surface: signatures unchanged. Output changes for any value that holds a single-namespace map, at any depth,
when the calling thread saw true. That includes every digest the shipped `mf` CLI computes over such a value,
because `mf` runs under babashka.

## Layer

Component `content-hash` only. Base branch: `main`.

## Changes in Detail

1. `core/pinned-pr-str` binds `*print-namespace-maps*` false beside the other five vars. Its docstring states the
   decision and its consequence; the "open decision" text is gone. The `digest/canonical-edn` and interface
   docstrings no longer list the var as an exception.
2. `printer-bindings-test` gains `namespaced-maps-hash-alike-under-either-binding`. A map with only `:member/*` keys
   is placed at top level, nested, and as a map key. For each placement, under both bindings, the canonical text is
   the full form and the digests are equal. The map-key case pairs the map with a key whose namespaces differ, so
   the order of the two keys flips if the comparator's printing is not pinned.

## Audit

Every namespace that requires `ai.miniforge.content-hash.interface`, from
`grep -rn "content-hash" --include=*.clj components bases projects`. "Moves" means the hashed value can hold a map
whose keys all share one namespace, so a digest computed on a thread that saw true differs now. The "Moves" column
was measured: the test suites below ran with `canonical-edn` wrapped to compare, for every call, the pinned text with
the text printed under true, recorded by calling function.

| Caller | Moves | Stored, then recomputed | Consequence of a stored digest |
| --- | --- | --- | --- |
| agent-environment `ledger.printing/plain-content-hash` | no: binds false | yes | none |
| agent-worker `session/config-digest`, `admission/config-refusal` | yes | yes, binding | `config-digest-mismatch` |
| agent-worker `session/submission-identity` | no: a string | yes | none |
| artifact `publication-record/encode`, `decode` | no: a string | yes | none |
| artifact `publication-identity/content-digest` | no: vectors | no | none |
| evidence-bundle `collector/assemble-evidence-bundle` | yes | yes, `hash-errors` | bundle reported tampered |
| evidence-bundle `opsv-finalization-publication/sealed-bundle` | yes | yes, `hash-errors` | `:invalid-retained-seal` |
| evidence-bundle `edn-codec/encode` | yes | no | exported text form changes |
| knowledge `zettel.revision/compute-digest` | yes | yes, `update-zettel` | new revision id, trust reset |
| knowledge-pack `pack/compute-digest` | yes | yes, `verify` | `:pack/digest-mismatch` |
| opsv `core/experiment-pack-hash-impl` | yes | yes, preparation | `payloads-match?` fails |
| opsv-actuation `proposal/prepare-pr`, `governance/digest` | yes | yes, `content-bound?` | `ClaimedPr` record invalid |
| opsv-actuation `proposal/body` | yes | no | PR body text changes |
| opsv-provider-github `schema/content-bound?` | yes | check only | `AuthorizedPr` call invalid |
| phase-opsv `environment-comparison/pin`, `compare-observation` | yes | yes | `:contract-mismatch` |
| phase-opsv `kubernetes-preparation/correlated?`, `payloads-match?` | yes | yes, retained | preparation refused |
| phase-opsv `model/synthesized-output`, `verification-result/attach-verification` | yes | yes | policy hash moves |
| phase-opsv `verification-run/request-values` | yes | yes, preparation | `payloads-match?` fails |
| phase-opsv `kubernetes-load-request`, `-replica-request`, `-owned-load-proposal` | no: string keys | yes | none |
| phase-opsv `kubernetes-load-binding`, `-replica-binding`, `recovery-effect-gate` | no | yes, in grants | none |
| phase-opsv `kubernetes-recovery-plan`, `recovery-plan-gate`, `recovery-plan-material` | no | yes | none |
| qualification `run/assemble-report`, `build/deps-hash`, `verdict/plain-data?` | no: binds false | no | none |
| workbench-etl-adapter `config/factor-inventory`, `evaluation/provenance` | not observed | exported | see below |
| workbench-orchestration-adapter `evaluation` hashes | no | exported | none |

Test-only callers (fixtures in execution-grant, evidence-bundle and phase-opsv) compute a digest and check it in the
same run, so both sides move together. No test pins a literal content-hash output: the 64-hex literals in these
suites are SHA-256 of fixed strings in event-stream, or forged values such as all zeros.

workbench-etl-adapter writes `canonical-edn` of each config leaf into the factor inventory it exports. A leaf is a
scalar, an empty collection or a set; only a set that holds a single-namespace map would print differently, and none
did in the tests.

## Stored digests that stop verifying

Each of these is stored by a process that saw true and later recomputed by a process that sees false:

1. Evidence bundles. `collector/assemble-evidence-bundle` seals `:evidence/content-hash`. `:evidence/outcome` is a
   required map of `:outcome/*` keys, so every bundle sealed by `mf` moves. `mf evidence list`, `show` and `export`
   read `~/.miniforge/evidence/*.edn` and call `validate-published-bundle`; `canonical-validation/hash-errors`
   reports `:content-hash-mismatch`, and the CLI rejects the bundle. N6 section 2.14 says such a bundle MUST be
   reported as tampered. In this repository the only writer to that directory is `mf evidence export`, whose
   default destination is `<id>-export.edn` there.
2. OPSV published seals. `finalization-retained/restore!` reads the sealed bundle from the artifact directory and
   `opsv-sealed-restoration/attempt!` validates it again; a bundle sealed before the change fails with
   `:invalid-retained-seal`, so a run resumed across the upgrade cannot finalize.
3. OPSV PR effects. The payload behind `:pr/payload-hash` has only `:pr/*` keys. A durable effect record in
   `:committing`, written before the change, fails `ClaimedPr` (`execution-schema/content-bound?`) and
   `AuthorizedPr` (`opsv-provider-github.schema/content-bound?`) after it.
4. OPSV comparison pins and preparations. `environment-comparison/pin` hashes the comparison contract, and
   `kubernetes-preparation/correlated?` recomputes it with the candidate policy and experiment-pack hashes. A
   preparation retained before the change fails `correlated?` after it, and `compare-observation` reports
   `:contract-mismatch`. The Kubernetes request payloads, the grant bindings over them and the recovery plans use
   string or unqualified keys and did not move in any test.
5. Zettels. `zettel.revision/compute-digest` hashes a projection of only `:zettel/*` keys, so every zettel's
   `:zettel/digest` and `:zettel/revision-id` move. `lifecycle/update-zettel` compares the old and new revision id
   and resets trust to `:untrusted` when they differ, so a trusted zettel stored before the change loses its trust
   on its next update, even when its content is unchanged. The file-backed knowledge store has no caller in this
   repository, so the stored zettels at risk belong to a consuming application.
6. Knowledge packs. `pack/compute-digest` hashes only `:pack/*` keys; `verify` reports `:pack/digest-mismatch` for
   every pack stamped before the change. No production caller in this repository verifies packs yet.
7. Agent-worker bindings. `:worker/config-digest` over a `:config/*` map; a binding made before the change is
   refused with `config-digest-mismatch`. The worker's own ledger is in memory, so this needs a caller that keeps
   bindings across an upgrade. Only the opt-in agent-environments project includes it.
8. A downstream repository. thesium-workflows' `inference-evidence` depends on this component by `:local/root`;
   its `verify-record` hashes a map of only `:inference-evidence/*` keys, so every stored record reports
   `:valid? false` once it builds against this change.

The PR body that `proposal/body` builds embeds `canonical-edn` of the verification result. Its text form changes;
both forms read back as the same value.

## Testing Plan

Every JVM run below started through clojure.main, so the test thread saw `*print-namespace-maps*` true, the value
under which the old digests were computed.

1. content-hash under poly: 8 namespaces, 48 tests, 122 assertions, 0 failures. Under babashka: 7 namespaces, 35
   tests, 85 assertions, 0 failures. `instant-canonicalization-test` does not load under babashka on `main` either.
2. Mutants, each failing the new test:
   1. The `*print-namespace-maps*` pin removed: all three placements fail.
   2. The `canonical-compare` fallback printing with bare `pr-str`: the map-key placement fails.
3. The test suites of content-hash and the 14 components that call it, in one `clojure -M:dev:test` run with the
   audit wrapper: 203 namespaces, 1435 tests, 8210 assertions, 0 failures.
4. The 59 phase-opsv integration test namespaces in projects/miniforge, with the audit wrapper: 372 tests, 9497
   assertions, 0 failures.
5. Under babashka, as `mf` runs, `origin/main` and this branch give different digests for an OPSV PR payload, a
   zettel projection and a map holding `:evidence/outcome`, and the same digest for a map with unqualified keys.
6. The pre-commit hook passed: commit budget, poly check, clj-kondo, stratum-lint, smoke and GraalVM tests.

No suite failed, because every test computes a digest and checks it in the same thread. The failures are in data
stored before the change, which no test holds.

## Deployment Plan

Not settled. Merging as is makes the stored data in "Stored digests that stop verifying" fail its check on upgrade.
Options are to re-seal or re-stamp that data, to accept both forms when verifying, or to pin true instead, which
would move the agent-environment and qualification digests that already bind false.

## Related Issues/PRs

1. PR #2760: pinned the other five printer vars and recorded this decision as open.

## Checklist

- [x] `*print-namespace-maps*` pinned to false in `pinned-pr-str`
- [x] Test at top level, nested and as a map key, with mutants
- [x] Audit of every caller
- [ ] Operator decision on the stored-digest findings
- [ ] Copilot review addressed
