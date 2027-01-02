<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N15 — Collective-Cognition Evaluation Harness

**Version:** 0.4.0-draft
**Date:** 2027-01-02
**Status:** Draft
**Conformance:** MUST (core protocol); workspace-conditional sections per §0.4
**Class:** Extension spec (N7+)

**Implementation home:** minibench (kernel, adapters, fixtures) and workbench-contract; gates consumed by N14 §11

---

## 0. Status and Scope

### 0.1 Purpose

This specification defines how multi-agent architecture claims are evaluated in minibench.
It defines which hypotheses are separable, which conditions are compared, and how budgets are matched.
It also defines which pre-registered gates govern N14 staging. Its premise: most reported multi-agent gains
are explained by test-time compute scaling (best-of-N sampling plus synthesis). A new
architecture earns adoption only by beating matched-budget baselines, not single-condition
demonstrations.

### 0.2 Relationship to existing contracts

- **workbench-contract**: conditions are `RunVariant`s. The architecture condition is the
  `workflow` VariantRef; `axes` carries `budget_tier`, `ablation`, `scheduler`,
  `population`; replicates share `label` with distinct `run_id`.
- **minibench kernel**: `compare` renders the condition matrix; `diff` provides the
  regression gate against the incumbent condition.
- **miniforge N14**: supplies conditions C6/C7 (workspace, workspace-ablated) and the
  per-run accounting this spec consumes; §8 gates govern N14 stage promotion.
- **Methods review 2026-07-02**: gaps 1–4 (replication, comparability preconditions,
  provenance stamping, absence-as-divergence) are normative requirements here (§5).

### 0.3 Non-goals

- Short-answer reasoning benchmarks (MMLU-class). The task class here is long-horizon (§6).
- Leaderboard publication. This harness decides internal architecture questions.
- Cross-run knowledge reuse measurement (H5) — registered but deferred (§2).

### 0.4 Lifecycle coupling to N14

The harness is the instrument, not the hypothesis. Most of this specification is
architecture-agnostic and remains normative regardless of gate outcomes.
This covers the budget
protocol (§4), replication/comparability/provenance (§5), the task class (§6), metrics
(§7), the effect rule and pre-registration (§8.1, §8.3), and regression gating (§8.6).
Conditions C1–C5 remain the standing control set for any future architecture claim.

Workspace-conditional content — C6/C7 (§3), the ablation delta (§8.2), and Gates G0/G1
(§8.4–§8.5) — shares N14's speculative status (N14 §0.4). If Gate G0 fails and N14
demotes to Informative, these sections MUST be re-marked as an informative annex recording
the negative result. A later architecture claim MUST re-instantiate its own conditions,
ablation pairing, and pre-registered gates under the surviving core protocol.

### 0.5 Development comparisons are not gate evidence

A development comparison uses short synthetic fixtures under development conditions.
It does not establish this spec's control semantics, long-horizon task conformance, calibration or hard cost parity, and
is not gate evidence. Every such
report MUST state that G0 is not evaluated. Mock runs prove mechanics only.

## 1. Terminology

- **Condition**: a complete architecture configuration (§3) run against a task. The
  condition set is open: C1–C5 are the standing controls; C6/C7 are workspace-conditional
  (§0.4); future architecture claims add their own candidate conditions.
- **Budget tier**: a pinned resource allowance (normalized cost + wall-clock cap).
- **Replicate**: an independent run of (condition, task, tier); same variant `label`,
  distinct `run_id`.
- **Matched comparison**: conditions compared only within the same (task, tier).
- **Overhead fraction**: coordination tokens (workspace operations, projection rendering,
  inter-agent relay) divided by total participant tokens.
- **Ablation pair**: C6 vs. C7 on identical (task, tier, seed inputs).
- **Gate**: a pre-registered decision rule over experiment outcomes.
- **Selection/synthesis/closing pass**: a participant pass inside a condition that picks,
  fuses, or commits candidate outputs. Metered by the condition's budget. Distinct from
  the scoring judge (§7), which scores sealed metrics and is outside participant budgets.

## 2. Hypothesis registry

| Id | Hypothesis | Separating comparison |
|---|---|---|
| H1 | Sampling: additional inference alone explains gains | C1 vs. C2 |
| H2 | Diversity: heterogeneous models beat same-compute homogeneous sampling | C2 (best single model, N samples) vs. C3 (N models) |
| H3 | Aggregation: structured fusion beats pick-best | C2 vs. C2s; C4 vs. C3 |
| H4 | Collective cognition: persistent typed shared state beats equal-compute sampling, fusion, debate, and relay | C6 vs. best of C1–C5; C6 vs. C7 |
| H5 | Reuse: cross-run persistent knowledge adds capability (deferred; requires N14 post-v1 cross-run workspaces) | reserved |

H4 is the claim under test. H1–H3 conditions are controls; without them, any C6 gain is
attributable to compute scaling. Published external results bearing on H1–H3 (sampling-and-
voting scaling; equal-budget single-agent parity; single-best-model self-mixture beating
multi-model mixtures) justify treating H1–H3 as the default explanation.
The burden of proof sits on H4.

## 3. Conditions (normative set)

| Id | Condition | Definition |
|---|---|---|
| C1 | single-agent | One agent, one continuous session with tools, full tier budget; self-directed iteration permitted; no fresh-context resampling |
| C2 | best-of-N | One model, N independent attempts, a selection pass picks the winner |
| C2s | best-of-N + synthesis | C2's model and attempt count, with a synthesis pass replacing the selection pass (isolates aggregation from diversity) |
| C3 | independent + synthesis | N heterogeneous agents, independent attempts, one synthesis pass (mixture-of-agents proper) |
| C4 | sequential debate | r debate rounds (r pinned per manifest), each agent sees prior prose, a closing pass commits the answer |
| C5 | static pipeline (incumbent) | Fixed role relay (interpreter → proposer → implementer → verifier → synthesizer) with the N2-style validate/repair loop and bounded review-comment rounds (pinned per manifest); transcript handoff, no shared graph |
| C6 | workspace | N14 deliberation run (stage per experiment manifest) |
| C7 | workspace-ablated | C6 with `cross_visibility: none` (N14 §4.4); all else identical |

Requirements: every experiment MUST include C1 and C2 (the compute-scaling controls).
Experiments evaluating the workspace claim (H4) MUST include C6 and MUST pair C7 with it.
An experiment evaluating a different candidate architecture substitutes its own condition
under the same control set (§0.4) and MUST define an analogous ablation pairing. C2s is
REQUIRED in any experiment claiming an H3 result and OPTIONAL otherwise. C5 exists to
separate "roles + relay" from "shared typed state" — if C6 only matches C5, the graph is
not earning its overhead. Population pinning: each condition's manifest MUST enumerate
exact model ids, role bindings, and prompts. C2's model MUST be the strongest single model
available to the candidate condition's population.

Condition envelope: a condition is a complete policy for spending its tier budget.
Internal iteration — self-review, test-and-repair loops, review-comment resolution — is a
condition feature, executed inside the run and metered by the budget (§4). Participants
MAY author and run their own tests and any visible repository suite. The sealed acceptance
suite (§6) is executed exactly once, after the run terminates, against the exported
artifact. No condition receives feedback from it at any point.

## 4. Budget protocol

- **Currency**: normalized cost computed from a price table pinned (hashed) in the experiment manifest.
  A wall-clock ceiling also applies. Token counts are recorded but cost is the
  matching currency (heterogeneous populations make raw tokens incomparable).
- **Tiers**: every experiment MUST run ≥2 tiers. Results are reported as cost-quality
  points per tier, forming per-condition curves. Claims of superiority MUST cite matched
  tiers; cross-tier comparison is void.
- **Ceiling semantics**: the tier is a hard allowance ceiling, harness-enforced —
  exhaustion triggers the condition's own termination semantics, so overspend cannot
  occur by construction. Underspend from legitimate early termination (success, closure)
  is a valid result; realized spend is recorded and reported, never grounds for
  exclusion. Conditions are compared at matched allowance, not matched realized spend.
- **Accounting classes**: participant tokens split into object-level (task reasoning,
  artifact production) vs. coordination overhead (workspace operations, projections,
  relay/synthesis scaffolding). Judge/scoring tokens are outside participant budgets.
  Overhead fraction is a first-class reported metric per run.
- Budget exhaustion mid-run follows each condition's own termination semantics (for C6,
  N14 §7 forced synthesis); the partial result is scored, not discarded.

## 5. Replication, comparability, provenance

- **Replication**: k ≥ 3 replicates per (condition, task, tier). The kernel MUST group replicates by full cell identity.
  That identity comprises `experiment_id`, task input `source_hashes`, and the entire `variant` value excluding `label`.
  It includes every populated `variant.*` field (`workflow`, `prompt`, `model`, `method`) and all `axes` (including
  `budget_tier` and `ablation`).
  The sole replicate distinguisher is `run_id`. Model identity
  lives in exactly one place per condition: single-model conditions MUST populate the
  contract's `variant.model` field. Multi-model conditions leave `model` unset and MUST
  carry their manifest-pinned population id in a `population` axis. `label` is
  display-only and MUST NOT be a grouping key (existing producers use coarse labels such
  as "baseline"). Per cell, aggregate: mean/min–max
  score, majority status, within-cell spread. A row is divergent only when stable across
  replicates.
- **Concurrent baselines**: baseline conditions are re-run within each experiment at the
  same (task, tier). Historical baseline results MUST NOT substitute (prices, registry,
  and task versions drift, breaking the paired comparison).
- **Comparability preconditions**: `compare` MUST fail under the conditions below, rejecting the comparison and naming
  the offending snapshots.
  Conditions: mixed `experiment_id`, mixed registry version,
  mixed product, duplicate `state_var_id` within a snapshot, or non-replicate label
  collisions. Axes declared as varying in the manifest are exempt. Implementations MAY
  additionally emit warnings, but a warning is never a substitute for the failure.
- **Provenance stamping**: every snapshot MUST carry `source_hashes` of task inputs, the
  policy/evaluator version, judge model id + rubric hash, and price-table hash. Uniformity
  within an experiment is a precondition unless the axis is declared as varying.
- **Absence is divergence**: a condition producing no evaluation for a state variable
  (crash, timeout, refusal) MUST surface as coverage divergence. This is scored as failure for that
  variable — not as a missing cell.

## 6. Task class

### 6.1 Requirements

A conforming task MUST have all of:

1. **Underdetermined specification**: ≥2 injected contradictions or ambiguities between
   stakeholder inputs, each with a sealed intended resolution.
2. **Multi-constraint acceptance**: ≥3 interacting constraints such that locally reasonable
   choices violate a distant constraint.
3. **Execution-verifiable success**: hidden acceptance tests runnable in a capsule.
4. **Evidence-gathering component**: at least one question answerable only by inspecting
   the provided repository/telemetry/fixtures, not by prior knowledge.
5. **Long horizon**: reference solution requires state exceeding a single context window at the task's lowest budget tier.
   This is where shared persistent state can matter at all.
6. **Decision-record deliverable**: the run must output what was decided, against which
   alternatives, and why.

### 6.2 Packaging and sealing

A task ships as: seeded repository, stakeholder inputs, telemetry/fixtures, hidden test
suite, coverage checklist, decision-record rubric, and the sealed resolutions. Participants
MUST NOT be able to read sealed material (harness-enforced via capsule environment). All
fixture content MUST be synthetic and identifiable as synthetic; no real names, quantified
outcomes styled as real evidence, or plausible-real identifiers. Tasks are versioned;
result comparisons across task versions are void.

### 6.3 Calibration

A task qualifies for gate use only after calibration establishes that it can discriminate:

1. **Solvability**: the task author's reference solution MUST pass the full hidden
   acceptance suite. No LLM is involved in this proof.
2. **Discrimination**: in calibration runs at the experiment's budget tiers, the baseline
   conditions MUST neither saturate (all replicates pass) nor floor (all replicates fail).
   A saturated or floored task MUST be revised or excluded before manifest pinning.
3. **Separation of data**: calibration runs MUST NOT be reused as gate data.

### 6.4 Acceptance suite construction

The suite is authored together with the reference solution, before manifest pinning, and
sealed. It MUST contain four test classes:

1. **Resolution tests** (must-pass): one or more per injected contradiction, encoding the
   sealed intended resolution's observable behavior.
2. **Invariant tests** (must-pass): one per mechanically checkable `:hard` constraint.
3. **Regression tests** (must-pass): the seeded repository's visible suite still passes.
4. **Evidence-integration tests**: behavior that is correct only if the run consulted the
   packaged telemetry/fixtures (guards against prior-knowledge shortcuts).

Must-pass designation is pinned with the manifest. For each contradiction the author MUST supply at least one
**distractor solution**.
This typically implements a single stakeholder's demand literally. The suite MUST fail every distractor. Solvability
(§6.3) plus distractor rejection constitute the suite's validity proof.

## 7. Metrics and scoring

Per run, the snapshot MUST record these as state variables (thresholds pinned in the
registry entry):

- **success** — primary; binary; execution-scored. A run MUST export an artifact and a
  decision record. success = 1 iff the artifact passes every must-pass test in the sealed acceptance suite AND violates
  zero `:hard` constraints.
  Each must-pass test encodes one
  requirement of the sealed intended resolution (§6.1). The passed fraction is recorded as
  `success_partial` for diagnostics; gates (§8.4–§8.5) read only the binary. A run that
  exports no artifact scores 0.
- **coverage** — requirement checklist fraction (judge-scored; judge model pinned and
  disjoint from participant models)
- **contradiction handling** — sealed-resolution match per injected contradiction (judge-scored)
- **constraint violations** — count, from tests + judge
- **decision-record quality** — rubric score (judge-scored)
- **cost**, **wall-clock**, **tokens by class**, **activation/attempt count**
- **overhead fraction** (§4)
- **hypothesis diversity** — count of live alternatives at budget midpoint (anti-anchoring
  signal; C4–C7). Both members of an ablation pair MUST emit it so blinding's effect on
  alternative preservation is itself measurable.
- **failure category** — closed v1 set, judge-coded with human spot-check: specification
  misread, premature consensus, livelock/loop, lost context, verification skipped,
  coordination overhead exhaustion, other

## 8. Analysis and gates

### 8.1 Effect rule

An effect is claimed only when between-condition spread exceeds within-condition (replicate) spread on the same (task, tier).
This must hold consistently across replicates. Otherwise the
result is reported as null. The matrix MUST display within-cell spread next to
between-condition spread.

Replicate counts at this scale support pre-registered decision rules, not significance
tests. Reported uncertainty MUST use exact (binomial) intervals. A manifest that states a
p-value or power criterion MUST pin the replicate count that delivers it. Results MUST
NOT be described with significance language the pinned counts cannot support.

For binary success, the manifest MUST define an explicit paired comparison,
practical effect margin and uncertainty method. The informal spread criterion
above MUST NOT be interpreted as a statistical test or require a binary min–max
range to exceed another binary range. Small development samples MUST NOT be
reported as significant. All closing, synthesis and selection passes consume the
same total matched allowance; a reserved closure pass is not extra participant
compute outside that allowance.

### 8.2 Ablation delta

For every ablation pair, delta = C6 − C7 per metric per (task, tier).
The ablation delta directly measures whether shared state is load-bearing.
If C6 beats baselines but delta ≈ 0, the win comes from population/roles/budget shape, not the workspace.
In that case it MUST be reported as such.

### 8.3 Pre-registration

Exact thresholds (task count, replicate count, win margins, overhead ceilings) MUST be
pinned in the experiment manifest before runs execute. Manifests are content-addressed;
post-hoc threshold edits void the experiment.

Gate reports MUST distinguish `:not-evaluated`, `:pass` and `:fail`. Before scoring, verify the
preregistered manifest, every required condition, task, tier, distinct replicate and comparability
check. Missing cells, invalid provenance or inadequate coverage of the required experiment MUST yield
`:not-evaluated` with reasons. A recorded failed attempt counts as a replicate and scores under §5.
Development comparisons always remain unevaluated. Only a complete eligible experiment can pass or fail.
Neither verdict permits live deployment. N1 §3.3.5 scores required refusals separately from §7.

### 8.4 Gate G0 — N14 Stage 0 → Stage 1 (build the substrate?)

Run C1, C2, C4, C6, C7 (C6 at N14 Stage 0) on ≥5 conforming tasks × ≥3 replicates × ≥2
tiers. Promote iff both:

1. C6 beats or ties the best of C1/C2/C4 on **success** at a matched tier on the majority of tasks, under §8.1.
   There is no tier where C6 is dominated across the board; and
2. the ablation delta on **success** or **coverage** is positive under §8.1.

Fail → retain the negative result and demote the tested N14 edition under N14 §0.4 and §0.4 above.
C2/C3 remain available as ordinary workflows.

### 8.5 Gate G1 — N14 Stage 1 → Stage 2

Use the G0 coverage and performance criteria plus C3 and C5. C6 MUST beat C5 (§3).
Overhead fraction MUST be under the manifest ceiling.
C6's cost-quality curve MUST NOT be dominated by any baseline curve
across the tested tiers. A complete failure retains Stage 1 under N14 §0.4.

### 8.6 Regression gate

Once any condition is adopted as incumbent for a task class, subsequent architecture changes run `diff` against the
incumbent baseline.
A change that worsens success or cost at matched
tier blocks adoption.

## 9. Reporting

Each experiment reports the following outputs.
Outputs include the condition × state-variable matrix (aggregated cells with spread) and per-condition cost-quality curves.
They also include ablation deltas, failure-category distribution, and the gate verdict with the manifest hash it was
judged under.
Reports are N6-style artifacts:
inputs, registry, and manifest pinned by digest.

## 10. Minimal compliant implementation (MCI)

An MCI MUST:

- run one experiment with C1, C2, C6, C7 on ≥2 conforming tasks, ≥3 replicates, ≥2 tiers
- enforce §5 comparability preconditions and replicate aggregation in `compare`
- produce the §9 report including overhead fraction, ablation delta and G0 status. The minimum run
  MUST report `:not-evaluated` unless expanded to meet all §8.4 requirements
- demonstrate absence-as-divergence with one induced crash run

## 11. Conformance Requirements

| ID | Level | Requirement |
|----|-------|-------------|
| N15.CH.1 | MUST | Register a hypothesis before running the condition that tests it (§2). |
| N15.CH.2 | MUST | Match budgets across conditions so a result is not a spend artifact (§4). |
| N15.CH.3 | MUST | Replicate to the §5 replication count before reporting an effect. |
| N15.CH.4 | MUST | Record provenance sufficient to re-run a condition exactly (§5). |
| N15.CH.5 | MUST | Score against the pre-registered metrics of §7, not metrics chosen after the fact. |
| N15.CH.6 | MUST | Report a negative result with the same rigor as a positive one (§9). |

### 11.1 Test Obligations

1. A condition run twice from its recorded provenance produces the same
   configuration.
2. Budget parity between conditions is verifiable from the run record.
3. A gate decision cites the pre-registered metric it was evaluated against.
4. Omit C4, a required replicate or the fifth task independently. Each blocks G0 without demotion.
5. A complete losing G0 demotes only the tested edition. A missing C5 prevents a G1 decision.

---

---

## Annex A — Implementation Conformance Status (informative)

This annex is **informative**, recording implementation state as of 2026-11-02.

### A.1 Development Harness and Remaining Gate Requirements

A synthetic development runner exists: `components/deliberation-harness` with
`bases/deliberation-lab`, packaged by `projects/deliberation-lab`. It provides
development comparisons, allowance tiers, replicates, pinned hashes, observed
metering, recorded failures, deterministic scoring, paired descriptive deltas and
replay. It is not a conforming gate harness: the hypothesis registry (§2), full
controls, hard normalized-cost reservation (§4), overhead classification,
calibrated long-horizon tasks and sealed executable artifact evaluation remain
unimplemented. G0 has not been evaluated.

`minibench` is the adjacent evaluation substrate in this workspace and is the
natural host for §4's budget matching and §7's metrics.
No new component is needed for that hosting role.

### A.2 Why This One Matters First

N15 gates N14: §8's G0 decides whether the shared-deliberation workspace is
kept or demoted. Until the harness exists, that gate cannot be run, so N14
stays speculative indefinitely. Of the four specs in this group, N15 is the one
whose absence blocks another spec's disposition.

---

**Version History:**

- 0.4.0-draft (2027-01-02): Distinguish insufficient evidence from negative results for both gates.
- 0.3.0-draft (2026-11-02): distinguish development comparisons from gate evidence;
  clarify paired binary comparisons, closure inside the total allowance, and
  version-scoped negative results.

- 0.1.0-draft (2026-07-22): Initial collective-cognition evaluation harness specification
