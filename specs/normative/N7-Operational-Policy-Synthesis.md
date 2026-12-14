<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N7 — Operational Policy Synthesis With Verification

**Version:** 0.5.0-draft
**Date:** 2026-12-09
**Status:** Complete
**Conformance:** MUST
**Class:** Extension spec (N7+)

## 0. Status and scope

### 0.1 Purpose

This specification defines **Operational Policy Synthesis with Verification** (OPSV).
This Fleet Mode capability discovers scaling signals and performance bottlenecks via governed experiments.
It synthesizes operational policies, verifies them against explicit acceptance criteria, and emits fixes as auditable artifacts.

### 0.2 Relationship to core and later extensions

OPSV is an extension of existing Miniforge normative contracts:

- **N1**: introduces new *concepts* (Experiment Pack, Operational Policy, Actuation Mode,
          Verification) as specializations of Workflow/Policy Pack/Artifact/Evidence.
          Now landed in N1 §2.11–§2.14 and §13 (glossary).
- **N2**: supplies the phase lifecycle, gate, and bounded-loop contracts that the `opsv.*`
          workflow family specializes in this specification.
- **N3**: adds required event types for experiments and verification.
          Now landed in N3 §3.14 (OPSV Events).
- **N4**: defines new gates and policy-pack controls for experiment governance, safety, and actuation.
          Now landed in N4 §5.1.5 (OPSV Gates Pack).
- **N5**: defines Fleet Mode command surfaces and navigation primitives for experiments and policy diffs.
          Now landed in N5 §2.3.3 (OPSV Commands) and §3.2.6 (OPSV Drill-Down View).
- **N6**: defines evidence bundle requirements for experiment provenance, reproducibility, and
          verification artifacts. Now landed in N6 §2.8 (OPSV Evidence) and §3.1.1 (artifact types).
- **N8**: supplies emergency-stop and safe-mode behavior for active OPSV runs (§3.1.4, §3.4).
- **N10/Ariadne**: govern temporary experiments, recovery, PR creation, and direct apply as external effects using
  DecisionEnvelopes, ExecutionGrants, EffectTransactions, rollback verification,
  postconditions, audit events, and evidence.

### 0.3 Non-goals

OPSV SHALL NOT:

- require machine learning or reinforcement learning to be correct; deterministic and heuristic convergence is sufficient.
- attempt to fully replace platform-native autoscaling mechanisms; it synthesizes policies that target them.
- require production experiments; staging-only operation is compliant.

## 1. Terminology

### 1.1 Operational Policy

An **Operational Policy** is a versioned set of runtime configuration artifacts that control
service behavior under load, including at minimum:

- autoscaling configuration (replica scaling and/or event-driven scaling)
- resource sizing configuration (requests/limits recommendations or settings)
- runtime guardrails (rate limits, concurrency caps, circuit breaker settings) where applicable
- observability/alerting adjustments required to safely operate the policy

Operational Policy artifacts SHALL be emitted with provenance per N6.

### 1.2 Experiment Pack

An **Experiment Pack** is a versioned, declarative artifact that defines:

- workload model (traffic shape, mixes, datasets, warmup/cooldown)
- target environment(s) (cluster/namespace/service selectors)
- instrumentation requirements (metrics and traces that MUST be available)
- guardrails (abort criteria, blast radius limits, time windows)
- success criteria (SLO thresholds, stability criteria, cost ceilings)
- convergence strategy (search space, step sizes, stopping conditions)
- actuation intent (recommend-only, PR-only, or apply)

Experiment Packs SHALL be hash-addressed and recorded in the event stream and evidence bundle.

### 1.3 Verification

**Verification** executes an Experiment Pack (or a verification subset) against a candidate Operational Policy.
It produces an evidence bundle showing whether success criteria are satisfied.

### 1.4 Requested Actuation Mode

OPSV MUST support these requested actuation modes:

- **RECOMMEND_ONLY** (`:recommend-only`): produce policy proposals and evidence; no final policy changes are emitted.
- **PR_ONLY** (`:pr-only`): produce changes as PRs (or patch sets) against declared repos.
- **APPLY_ALLOWED** (`:apply-allowed`): request direct apply eligibility; it does not grant execution authority.

`APPLY_ALLOWED` MUST be disabled by default.

A requested mode is intent, not permission. The effective actuation decision MUST be
derived under §5.4. PR creation and direct apply remain governed N10 effects and require
valid authority at execution time.

Temporary staging effects MUST require the separate authority in §5.5.
An actuation mode alone MUST NOT authorize experiments, load, cleanup, or recovery.

## 2. System model

### 2.1 Inputs

An OPSV run MUST accept:

1. **Service Target Set**: the set of services Fleet Mode has access to (via repo selectors and/or runtime selectors).
2. **Environment Target Set**: staging and/or production-canary targets.
3. **Domain Description** (optional but recommended): SLOs, dependency topology, key request types, known bottlenecks.
4. **Experiment Pack**: provided or generated.

### 2.2 Outputs

An OPSV run MUST produce:

- **Operational Policy Proposal** (one or more) including:
  - scaling signals selected and justification
  - target thresholds, min/max bounds, stabilization behaviors
  - resource sizing proposals
  - any required runtime guardrails
- **Verification Result** with explicit pass/fail and reason codes
- **Evidence Bundle** per N6, including:
  - Experiment Pack hash and content
  - environment fingerprint (cluster, node pool, image digests, config)
  - normalized risk score and explainable factor records
  - metric queries and snapshots used for conclusions
  - artifacts emitted and diffs
- **Remediation Artifacts** depending on actuation mode (none, PRs, or applied changes)

## 3. Workflow requirements

### 3.1 Workflow family

Miniforge SHALL define an `opsv` workflow family with at least these phases:

1. **DISCOVER**

- Identify candidate scaling drivers and bottleneck hypotheses.
- Validate that required instrumentation exists; if not, emit an instrumentation remediation plan.

1. **PLAN**

- Produce or refine an Experiment Pack.
- Compute a risk score (see §5) and required approvals.

1. **EXECUTE**

- Run the experiment(s) against baseline and/or candidate policies.
- Enforce guardrails with automatic abort and evidence capture.

1. **CONVERGE**

- Iterate load and/or configuration within declared search space.
- Stop based on explicit stopping conditions (see §3.4).

1. **SYNTHESIZE**

- Emit Operational Policy Proposal(s) with ranked confidence and tradeoffs.

1. **VERIFY**

- Execute verification suite (may be subset of full experiment pack) and produce pass/fail.

1. **ACTUATE**

- Emit PRs or apply changes (only if allowed), then schedule drift monitoring triggers.

### 3.2 Fleet Mode integration

Fleet Mode SHALL be able to:

- run OPSV workflows across a target set with bounded concurrency
- present a per-service “policy state” view (current vs proposed vs verified)
- triage and drill-down into evidence bundles and event streams per N5/N6

### 3.3 “Fix them” requirement

When verification fails or discovery identifies a bottleneck, OPSV MUST be capable of producing at least one of:

- a scaling signal change (driver selection and thresholds)
- resource sizing change (requests/limits recommendation or PR)
- guardrail change (concurrency caps, rate limits) where the system has explicit templates and safety policies
- instrumentation change required for correctness (metrics/tracing), emitted as a separate PR bundle

OPSV SHALL NOT emit code changes unless explicitly requested by workflow intent and permitted by policy packs.

### 3.4 Convergence loop requirements

CONVERGE MUST be expressed as a bounded loop with:

- declared parameters (load step size, config step size)
- explicit stop conditions:
  - success criteria satisfied with headroom
  - guardrail abort triggered
  - maximum iterations reached
  - confidence threshold reached (deterministic heuristic acceptable)
- stabilization rules to avoid “chasing noise”:
  - minimum measurement window per step
  - required repetitions for pass/fail if variance exceeds declared tolerance

## 4. Data contracts

### 4.1 Experiment Pack schema (normative fields)

An Experiment Pack MUST use the N1 §2.12 namespaced top-level keys:

```clojure
{:experiment-pack/id string
 :experiment-pack/version string
 :experiment-pack/targets {:services [...] :environments [...]}
 :experiment-pack/workload
 {:profile keyword
  :mix [...]
  :warmup-seconds long
  :cooldown-seconds long}
 :experiment-pack/success-criteria {...}
 :experiment-pack/guardrails {...}
 :experiment-pack/convergence {...}
 :experiment-pack/actuation-intent keyword
 :experiment-pack/required-instrumentation [...]}
```

Success criteria MUST cover latency/error windows and stability, with optional
cost/resource ceilings. Guardrails MUST cover abort thresholds, blast radius,
and time windows. Convergence MUST define the search space, iteration limit,
and stop conditions. Actuation intent MUST be `:recommend-only`, `:pr-only`, or
`:apply-allowed`.

### 4.2 Operational Policy Proposal schema (normative fields)

A proposal MUST use the N1 §2.11 namespaced top-level keys:

```clojure
{:operational-policy/id string
 :operational-policy/version string
 :operational-policy/target-services [string ...]
 :operational-policy/target-envs [string ...]
 :operational-policy/scaling {...}
 :operational-policy/resources {...}
 :operational-policy/guardrails {...}
 :operational-policy/verification-summary
 {:passed? boolean :confidence keyword :caveats [string ...]}
 :operational-policy/rollback-plan {...}
 :operational-policy/evidence-refs [uuid ...]}
```

Scaling MUST include chosen drivers, thresholds, behaviors, and min/max bounds.
Resources MUST contain requests/limits recommendations or settings. The rollback
plan MUST identify a concrete N10-governed rollback action.

### 4.3 Event stream additions (N3 extension)

OPSV SHALL emit these event types with required minimal payloads:

- `:opsv.experiment/planned` (Experiment Pack hash, targets, risk score)
- `:opsv.experiment/started` (Experiment Pack hash, environment fingerprint)
- `:opsv/load-step` (step id, intended load, observed load)
- `:opsv.guardrail/abort` (trigger, threshold, observed, rollback action)
- `:opsv.convergence/iteration` (iteration id, params, observed metrics summary)
- `:opsv.policy/proposed` (policy hash, diff artifact refs, confidence)
- `:opsv.verification/result` (pass/fail, criteria evaluation, confidence, caveats)
- `:opsv.actuation/emitted` (requested/effective mode and correlated N10 effect records)
- `:opsv.actuation/disposition` (durable effect state, allowing decision, authority
  references, provider observations and failure detail)
- `:opsv.drift/detected` (signal, deviation, suggested re-run)

Every event MUST include `:opsv/evidence-bundle-id` for the preallocated OPSV
evidence bundle per N6 §2.8.
Governed effects MUST publish the proposal disposition before provider mutation and the durable outcome afterward,
including failure or uncertainty.

## 5. Governance and safety (N4 extension)

### 5.1 Risk scoring

OPSV MUST compute a risk score for each run using at least:

- environment class (staging vs prod-canary vs prod)
- blast radius configuration
- service criticality label (if available)
- whether actuation is requested

Risk score MUST determine required gates and approvals.

The risk result MUST contain a normalized score in `[0.0, 1.0]`, a level in
`:low`, `:medium`, `:high`, or `:critical`, and explainable factor records.
Each factor record MUST contain the input, contribution, and rationale. Policy packs map score/level thresholds
to approvals; implementations MUST NOT hide approval selection in an opaque model.

### 5.2 Gates

Policy packs SHALL define gates for:

- **Instrumentation Gate**: required signals exist and are reliable.
- **Environment Gate**: targets are allowed and within time windows.
- **Blast Radius Gate**: max changes bounded.
- **Abort Gate**: abort triggers configured.
- **Actuation Gate**: requested vs effective mode; apply requires an explicit allowlist.
- **Evidence Completeness Gate**: evidence bundle contains required fields before actuation.

If any gate fails, OPSV MUST produce remediation guidance as machine-readable output and human-readable summary.

### 5.3 Default posture

- Effective actuation MUST default to `:recommend-only`, as required by §9.
  PR emission remains a required capability, not permission to mutate by default.
- `APPLY_ALLOWED` MUST be disabled by default.
- Temporary experiment execution MUST be disabled by default and enabled separately under §5.5.
- Production targets MUST require explicit allowlisting in policy packs.
- All OPSV runs MUST support a global emergency stop.

An N8 emergency stop or safe-mode entry MUST prevent new OPSV effects, abort
active experiments at the next safe boundary, and revoke their mutation grants.
For staging trials, it MUST invoke the separately authorized recovery path
under §5.5 and record the disposition in N3/N6. Permanent policy rollback
follows §7.3. Safe mode MUST set effective actuation to
`:none` per N8's A0 posture.
An operator full stop MUST instead follow N8 §3.5: its dominant workload fence
MUST prohibit recovery as well as forward effects. It MUST NOT invoke this
section's rollback exception or claim baseline recovery from runtime destruction.

### 5.4 Effective actuation decision

Before PR emission or permanent policy mutation, OPSV MUST compute an effective actuation decision.
It MUST use the requested mode, verification result, N4 gate results, N8 safe-mode
state, and current Ariadne ExecutionGrant. The decision MAY reduce autonomy but MUST NOT
promote beyond the requested mode.

- `:none` emits only disposition evidence and is required when N8 forbids execution.
- `:recommend-only` alone never produces an external mutation; separate temporary effects MUST satisfy §5.5.
- `:pr-only` requires a matching active grant for the PR-creation effect.
- `:apply-allowed` requires successful verification, all gates, a valid exact
  `:effect/policy-apply` grant at execution time (N10 §1.6), a verified
  rollback plan, and configured postconditions.

The decision and every authority/effect reference MUST be recorded in N6 evidence.

### 5.5 Separate temporary staging experiment authority

Temporary experiment permission MUST be independent of requested and effective
actuation modes. Enabling it MUST require explicit runtime-owned configuration
and N4 admission for an exact staging target. Pack content or agent output alone
MUST NOT enable it. This permission MUST NOT authorize production experiments.

Before each candidate or load effect, the runtime MUST obtain a current allowing
DecisionEnvelope and matching ExecutionGrant under N10 §1.5. It MUST recheck N4
gates, N8 state, limits, and grant validity at commit. Missing, expired, revoked,
or mismatched authority MUST prevent mutation. Candidate SLO verification success
MUST NOT be a prerequisite for these trial effects; all other safety checks MUST remain.

Before the first effect, the runtime MUST retain the §6.3 comparison contract
and original baseline. It MUST independently approve and retain a viable bounded
plan for stopping load, cleaning up owned experiment resources, and restoring
that baseline. The plan MUST bind the attempt, original baseline, exact staging
target, permitted recovery operations, ownership rules, and recovery limits.
Plan approval MUST NOT itself authorize execution or substitute for an exact
recovery DecisionEnvelope, ExecutionGrant, or durable transaction.

Immediately before each recovery effect, the runtime MUST obtain a current
allowing decision and matching exact grant under N10 §1.5. It MUST first read
fresh provider preconditions and prove the identity of affected resources,
including a newly created Job's UID before cleanup. Provider-assigned identities
and post-trial resource versions need not be known at pretrial plan approval.
They MUST NOT be replaced by wildcard grants or inferred from a resource name.
Forward authority MUST NOT implicitly authorize recovery.

Effects MUST stay within predeclared payloads, resources, traffic destinations,
load limits, durations, and iteration budgets. Changing a payload or candidate
MUST require fresh admission and matching authority. A trial grant MUST NOT
authorize PR creation or leaving candidate configuration permanently applied.

Success, failure, abort, timeout, emergency stop, and safe-mode entry MUST terminate
load and trigger the separately authorized cleanup and baseline-recovery path.
N8 MUST fence new forward effects without granting unrestricted recovery powers.
An active N8 §3.5 full stop MUST supersede this compensation requirement.
Recovery remains unresolved until separately authorized in a fresh run under
the N2 checkpoint delta §11.
Cleanup MUST target only proven experiment-owned resources; uncertainty MUST
require reconciliation, never deletion of an unproven resource.

The runtime MUST verify load termination, cleanup, and baseline restoration under
§6.3. Missing or uncertain outcomes MUST prevent verification success and further
forward effects. It MUST preserve the failure and recovery disposition for operator
action, not report successful recovery from an adapter's acknowledgment alone.

Every temporary and recovery effect MUST use the existing N3 §3.14 governed
dispositions and N6 §2.8 evidence lineage. Temporary authority MUST NOT weaken
§5.4 final-actuation gates or §6.2 verification-failure semantics.

## 6. Verification requirements

### 6.1 Verification suite

Each proposal MUST have a defined verification suite derived from the Experiment Pack, minimally:

- a ramp test sufficient to observe scaling response
- a steady-state window to evaluate SLO compliance
- a stability window to detect oscillation and pod churn

### 6.2 Pass/fail semantics

Verification MUST evaluate each success criterion and produce:

- per-criterion result
- overall pass/fail
- confidence/caveat fields (e.g., variance high, dependency noise)

Verification failure MUST block direct apply and MUST NOT be overridden by a
policy pack. `PR_ONLY` MAY emit a failed candidate for review only when the PR
is marked ineligible for merge and includes the failed criteria and evidence.

### 6.3 Predeclared environment comparison

Before a verification attempt's first candidate mutation or load effect, OPSV
MUST retain an immutable comparison contract in its N6 verification-report
artifact lineage. The contract MUST bind the workflow run, verification attempt,
candidate content hash, and Experiment Pack content hash.
It MUST also bind the exact runtime target, original baseline observation, and
permitted candidate differences.
Changing the candidate or contract MUST require a new verification attempt and
fresh admission through the applicable N4/N8/N10 gates.

Candidate differences MUST specify exact expected values or content hashes for
the declared changes. Fields outside those changes MUST retain their baseline
values. Wildcard field exclusions, observations adopted as expectations after
execution, and an adapter's assertion that a difference is intentional MUST NOT
establish a match. Without a comparison contract, verification MUST retain exact
baseline matching; a runner needing candidate differences MUST fail closed.

Replica churn MAY differ from raw baseline identity only within predeclared
replica-count bounds and an explicit workload membership rule. Replacement
replicas MUST retain the declared workload/controller identity, approved template
and configuration, allowed node pools, and expected runtime image digests.
Cluster and namespace identity, unrelated resources, and undeclared changes MUST
remain drift-sensitive. Churn admission MUST NOT establish scaling stability or
SLO success; those remain separate §6.1–§6.2 criteria.

The comparison MUST preserve both the raw observations and the semantic
projection used to admit permitted differences. A missing, malformed,
uncorrelated, or out-of-contract observation MUST prevent verification success
and direct apply. Detected environment drift MUST use the existing N3 §3.14
drift event and N6 §2.8 evidence linkage.

The original baseline MUST remain the recovery reference, never the candidate's
observed state. Verified rollback MUST check restoration of baseline desired
configuration and runtime invariants using separately predeclared recovery
replica bounds and membership rules. It MUST NOT require recreating expired Pod
identities or accept the candidate expectation as the rollback baseline.
The contract, baseline, observations, and comparison outcomes MUST remain
traceable through the existing N6 verification-report artifacts. A comparison
contract grants no execution authority and MUST NOT bypass §5.4 or N10 recovery
authorization.

## 7. Emission and remediation

### 7.1 Artifact emission

All changes MUST be emitted as artifacts with provenance per N6:

- policy diffs
- experiment pack versions
- verification reports
- dashboard/query snapshots

### 7.2 PR emission (required)

`PR_ONLY` actuation MUST emit:

- at least one PR per target repo or a coordinated patch set
- included evidence bundle link/reference and rollback instructions in PR body
- Ariadne grant, decision-envelope, and effect-transaction references for the provider mutation

### 7.3 Apply emission (optional, gated)

`APPLY_ALLOWED` MAY apply changes directly only when §5.4 succeeds. Apply actions
MUST follow the N10 §1.6 `:effect/policy-apply` contract. Verification of the
rollback plan MUST precede apply; monitoring MUST check the declared
postconditions after apply. A failed postcondition MUST trigger separately
authorized rollback when the N8 posture allows it. The runtime MUST record both
outcomes as artifacts, events, and evidence. Recovery MUST be verified against
the retained original target state, not the observed candidate.
When required rollback is forbidden by N8 or lacks separate authority, the runtime MUST
retain unresolved rollback evidence instead of executing or claiming recovery.
N8 §3.5 full stop MUST supersede workload rollback here, as in §5.5.

## 8. CLI/TUI extensions (N5 extension)

Miniforge MUST implement the canonical N5 §2.3.3 commands under `fleet`:

- `fleet opsv plan …` → generate Experiment Packs and risk/gate status
- `fleet opsv run …` → execute and converge
- `fleet opsv verify …` → run verification suite
- `fleet opsv propose …` → emit policy proposals without actuation
- `fleet opsv emit …` → PR-only emission
- `fleet opsv apply …` → gated apply (if enabled)

The TUI SHALL provide drill-down:
Fleet → Service → OPSV Runs → (Experiment Pack, Events, Evidence, Policy Diff, Verification)

## 8.5 Conformance Requirements

Requirement IDs are stable identifiers for this spec's normative statements.
IDs are never reused; a withdrawn requirement is marked withdrawn.

| ID | Level | Requirement |
|----|-------|-------------|
| N7.EX.1 | MUST | Record an environment fingerprint for every experiment run (§3, §4). |
| N7.EX.2 | MUST | Abort on guardrail breach and separately authorize rollback, unless full stop requires containment without compensation (§5, N8 §3.5). |
| N7.EX.3 | MUST | Bound convergence by the declared iteration and budget limits (§3). |
| N7.EX.4 | MUST | Emit the §3.14 event family of N3 for every lifecycle transition. |
| N7.EX.5 | MUST | Default temporary experiments off and require separate staging authority before each effect (§5.5, N10 §1.5). |
| N7.EX.6 | MUST | Separately authorize and verify load termination, cleanup, and baseline recovery on ordinary trial exits; full stop prohibits workload compensation (§5.5, N8 §3.5). |
| N7.VF.1 | MUST | Evaluate verification against pre-declared criteria, not criteria chosen after the run (§6). |
| N7.VF.2 | MUST | Link every OPSV event and artifact to its evidence bundle per N6 (§4, §7.1). |
| N7.VF.3 | MUST | Bind permitted environment differences before effects and reject unrelated drift (§6.3). |
| N7.VF.4 | MUST | Preserve the original baseline and verify recovery against its declared invariants (§6.3). |
| N7.AC.1 | MUST | Default effective actuation to `:recommend-only`; PR emission and direct apply require the respective §5.4 authority checks (§5.3, §7.2, §7.3, §9). |
| N7.AC.2 | MUST | Use the N10 §1.6 permanent apply class and separately authorize rollback within its verified plan (§7.3). |
| N7.AC.3 | MUST | Record apply and performed or unresolved rollback outcomes as artifacts, events, and evidence on postcondition failure (§7.3). |
| N7.AC.4 | MUST | Include the evidence bundle reference and rollback instructions in every emitted PR body (§7.2). |

### 8.5.1 Test Obligations

1. A guardrail breach aborts the experiment and separately authorized rollback
   runs, unless full stop prohibits compensation. Both outcomes are observable
   on the stream (N7.EX.2).
2. A run's environment fingerprint is sufficient to detect drift on re-run
   (N7.EX.1).
3. `APPLY_ALLOWED` is refused when the §5.4 gate has not passed (N7.AC.1).
4. A failed postcondition produces both outcomes in evidence, not just the
   rollback (N7.AC.3).
5. An exact predeclared candidate change and bounded replica replacement match;
   an unrelated change, foreign replica, or out-of-bounds count does not (N7.VF.3).
6. A stale candidate/pack/target binding, changed contract, or expectation learned
   from execution cannot establish verification success (N7.VF.3).
7. Rollback checks the retained baseline, rejects candidate-state substitution,
   and admits replacement replicas only under the recovery contract (N7.VF.4).
8. Recommend-only without separate experiment authority performs no mutation;
   disabled, stale, foreign-target, and changed-payload grants refuse before mutation (N7.EX.5).
9. An admitted staging trial can precede candidate verification without enabling
   production trials, PR emission, or permanent apply (N7.EX.5).
10. Ordinary exits stop load and verify owned-resource cleanup and original-baseline
    recovery. Forward-grant revocation does not bypass recovery authorization.
    Full-stop exits instead fence all workload effects and retain unresolved
    recovery; existing recovery grants cannot bypass containment (N7.EX.6, N8 §3.5).
11. Uncertain effect or recovery outcomes remain explicit and prevent success
    and new forward effects (N7.EX.6).
12. A separately approved, retained bounded recovery plan precedes the trial;
    exact recovery grants use fresh post-trial preconditions and proven resource
    identity. Plan approval alone cannot authorize recovery, and a refused
    recovery grant leaves forward effects fenced with unresolved disposition
    evidence (N7.EX.6).

---

## 9. Minimal compliant implementation (MCI)

A minimal compliant OPSV implementation MUST:

- support staging-only operation
- execute all seven §3.1 phases through the shared N2 workflow lifecycle
- discover at least two candidate scaling drivers (e.g., CPU and a backlog/concurrency proxy if available)
- run step/ramp experiments with abort guardrails
- synthesize an HPA/KEDA-compatible policy proposal
- produce explainable risk and per-criterion verification results
- emit the §4.3 events and a complete N6 §2.8 evidence bundle
- support PR emission as N10-governed actions with provenance when the effective
  actuation mode permits it; recommendation-only runs MUST NOT create PRs
- default effective actuation to `:recommend-only`
- honor N8 emergency stop and record rollback/disposition evidence

---

## Annex A — Implementation Conformance Status (informative)

This annex is **informative**. It distinguishes verified behavior from
unverified end-to-end conformance.

### A.1 Implemented

N3 §3.14's OPSV event family is registered and has tested emitters, including
`opsv.actuation/disposition` for governed effect outcomes. The scheduled
drift producer remains open.

`components/opsv` implements canonical contracts and hashing, risk scoring,
bounded convergence, verification, and effective-actuation decisions. The
effective-actuation tests prove that direct apply is refused unless
verification, gates, capability, rollback, and postcondition prerequisites are
all present.

The `opsv` 1.0.0 workflow registers and executes all seven phases through the
shared N2 lifecycle with the simulated adapter. It discovers CPU and backlog
drivers, synthesizes an HPA/KEDA-compatible proposal, and assembles evidence.
It emits the required lifecycle and domain events and completes in `:recommend-only`
mode with no external effects.

The read-only evidence view correlates a sealed bundle with its linked
planning event to scope proposals to a service. A multi-service verdict
does not verify each service separately. The view does not observe deployment.

The governed PR coordinator has a GitHub adapter for exact-payload creation and
read-only reconciliation of uncertain outcomes. Tests exercise the runtime PR
path without creating a real PR.

Native staging primitives include bounded Kubernetes reads, Prometheus
criterion observations, inert load creation, governed replica trials and
baseline restoration. Focused tests cover independently authorized recovery
and observation of the original baseline. These tests do not establish
end-to-end native staging conformance.

### A.2 Specified, Not Verified

- **Native staging and recovery (§3, §5.5, §6).** The native primitives still
  need to be composed and verified across the seven-phase workflow, from load
  and convergence through abort, authorized cleanup and baseline recovery. The
  irreversible full-stop path and safe-checkpoint restart are not established
  by the ordinary stop and recovery tests.
- **Final apply (§7.3).** Governed temporary staging effects are not permanent
  policy apply. The final apply path with verified rollback and postcondition
  monitoring is not established.
- **CLI/TUI and drift (§3, §8).** The six canonical commands, Fleet drill-down,
  and scheduled drift producer are not implemented. Current policy still
  requires a live observation; the evidence view leaves it unknown.
- **Agent-budget use case.** The second OPSV domain and its pinned experiment
  fixture are not implemented.

---

**Version History:**

- 0.5.0-draft (2026-12-09): Bind permanent apply to N10 §1.6's distinct effect
  class and require separate rollback authority without expanding N8 exceptions.

- 0.4.2-draft (2026-11-15): Full stop supersedes the compensation exception;
  its authority and containment contract is owned by N8 §3.5.

- 0.4.1-draft (2026-11-06): Clarified operator-approved recovery timing:
  retain an independently approved bounded plan before trial.
  Obtain exact recovery grants just in time from fresh preconditions and proven identities.
- 0.4.0-draft (2026-11-04): Added operator-approved separate temporary staging
  experiment authority, with default-off execution and separately authorized,
  verified cleanup and baseline recovery. Final-actuation gates remain unchanged.
- 0.3.4-draft (2026-11-03): Formalized the operator-approved candidate-aware
  environment comparison and retained-baseline recovery contract (§6.3).
- 0.3.3-draft (2026-09-29): Aligned N7.AC.1 and §5.3 with the §9 recommendation-only
  default; retained mandatory governed PR capability and optional gated apply
- 0.3.2-draft (2026-09-28): Added governed disposition events and emission timing
  for proposed, terminal and uncertain outcomes; aligned the N3 event contract
- 0.3.1-draft (2026-09-08): Reconciled the informative implementation annex
  after canonical contracts, pure domain policy, the seven-phase workflow,
  event projection, and the deterministic staging MCI landed
- 0.3.0-draft (2026-08-10): Added stable conformance requirement IDs, test
  obligations, and the informative implementation-conformance annex
- 0.2.1-draft (2026-08-06): Replaced stale N10 intent/OIR/capability
  correlation with the adopted Ariadne DecisionEnvelope, ExecutionGrant, and
  EffectTransaction contracts
- 0.2.0-draft (2026-08-04): Reconciled canonical schemas, events, evidence,
  requested/effective actuation, verification blocking, N8 safe mode, and N10 effects
- 0.1.0-draft (2026-02-01): Initial OPSV extension specification
