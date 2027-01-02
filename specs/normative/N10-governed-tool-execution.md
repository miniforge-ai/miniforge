<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N10 — Governed Tool Execution

**Version:** 0.8.0-draft
**Date:** 2027-01-02
**Status:** Draft
**Conformance:** MUST

---

## 1. Purpose and Scope

This specification defines the architecture for safe, bounded, and auditable execution
of tool actions by Miniforge agents against external systems.

The system MUST enable useful autonomous workflows while preventing catastrophic
operations such as:

- deletion of production databases or backups
- modification of identity, audit, or encryption systems
- large-scale unintended infrastructure changes
- credential leakage or privilege escalation

The core model: agents request effects, while the runtime decides through an
Ariadne DecisionEnvelope and executes only under a bounded ExecutionGrant and a
durable EffectTransaction.

### 1.1 Ariadne adoption profile

The accepted Ariadne adoption RFC supersedes this document's older Operational
IR and capability objects. Miniforge implementations MUST use the runtime-owned
`DecisionEnvelope`, `ExecutionGrant`, and `EffectTransaction` contracts and MUST
NOT implement a parallel capability broker. Sections that retain the older
intent/OIR/capability vocabulary describe design inputs only; where they conflict
with this profile, this profile governs.

Legacy material is explicitly informative in §2 and §6 in full.
This also covers Intent-, Operational-IR-, Capability-, and Capability-Broker-dependent
clauses in §§3–5, §§7–10, §12, and §§13.2–13.4, including their architecture and
glossary references in §§14–17. Within that material, every `REQUIRED` or
`OPTIONAL` field annotation and every `MUST` or `MUST NOT` statement has no
independent conformance force. Implementations MUST express the underlying
safety requirement through the adopted Ariadne contracts. All other clauses
remain normative.

Governed-effect evidence MUST correlate the durable transaction, the grant
rechecked at commit, and the runtime decision that allowed it:

```clojure
{:evidence/effect-id uuid
 :evidence/grant-id uuid
 :evidence/envelope-id uuid}
```

At commit, the durable proposed effect MUST satisfy the grant's recorded scope.
A parallel caller-supplied scope MUST NOT override the durable proposal.

The existing Ariadne contracts MUST bind attempt-owned workflow effects through authenticated issued and proposed fields.
Those fields MUST carry the verified Workflow UUID, identity digest, attempt UUID and fence generation (N1 §2.34).
A grant MUST scope
its action, target and payload, and delegation MUST NOT weaken the identity's constraints. At commit and dispatch,
verify these bindings, current authority, policy and fencing against the actual durable effect proposal. A valid
signature copied from another run or older attempt MUST NOT authorize work. Missing or unenforced bindings MUST
NOT execute governed effects, including resumed, retried and recovery effects. Any needed new-attempt grant is
freshly issued; restore never revives one. Use the existing execution-grant/effect-transaction contracts, not a
second capability broker. Run-owned containment under N8 §3.5 MUST bind the run and identity digest and
require independent containment authority without reopening an attempt. It MUST NOT authorize workload effects.

### 1.2 What This Specification Defines

- Operational intent and IR design input (§2, informative legacy material)
- Action classification and tool-declared risk (§3)
- Verification pipeline (§4)
- Validation requirements (§5)
- Capability model and lifecycle design input (§6, informative legacy material)
- Execution capsule isolation (§7)
- Crown jewel protection (§8)
- Postcondition monitoring (§9)
- Safety invariants (§10)
- External system integration (§11)
- Audit integration (§12)
- Conformance requirements (§13)

### 1.3 What This Specification Does Not Define

- Fleet governance and trust scoring (future N12 enterprise extension)
- Specific diagnostic or incident workflows (informative: I-INCIDENT-DIAGNOSTICS)
- Extended validation strategies beyond static analysis and provider dry-run
  (informative: I-VALIDATION-STRATEGIES)

### 1.4 Design Principles

1. **Intent over command** — agents declare what they want to achieve, not which
   commands to run
2. **Tool-declared risk** — action classification is a property of the tool definition,
   not the agent's judgment
3. **Progressive trust** — start with observation, earn autonomy through demonstrated
   safety
4. **Fail closed** — deny when uncertain; never allow by default
5. **Capsule isolation** — every tool execution runs in a bounded, destroyable context
6. **Evidence everywhere** — every action produces audit evidence linked to N6 bundles

### 1.5 OPSV temporary staging effects

N7 §5.5 MUST specialize the adopted Ariadne execution path, not introduce a
parallel broker or treat actuation intent as authority. Temporary candidate
configuration MUST use `:effect/deploy` with an OPSV-specific exact scope.
Load generation and its owned-resource lifecycle MUST use the distinct
`:effect/load-test` class. Existing generic deployment grants MUST NOT acquire
trial, load, or recovery authority implicitly.

Each grant and durable proposal MUST bind the workflow, verification attempt,
candidate hash, Experiment Pack hash, and retained comparison-contract reference.
They MUST also bind the staging environment, exact runtime target, operation,
and canonical payload hash.
Scope MUST include affected resources, traffic destinations, effect duration,
and applicable load/count limits. Wildcards and caller-supplied assertions of
staging identity or ownership MUST NOT establish authority.

The commit path MUST compare that scope against the durable proposal, using
current authority and fresh N8 fencing. Payload changes MUST invalidate prior
approval. Grants MUST be time-bounded, revocable, non-delegable, and limited to
the declared effect count. Retries MUST retain idempotency and reconcile unknown
outcomes before risking duplicate effects. A deployment grant MUST NOT authorize
load generation; a load grant MUST NOT authorize arbitrary deployment or commands.

Cleanup and baseline restoration MUST use separately scoped allowing decisions,
grants, and durable transactions. Recovery authority MUST remain independent of
revoked or expired forward grants and MUST NOT permit new trials. Cleanup MUST
bind proven resource identity and provider preconditions; a reused resource name
MUST NOT authorize deletion of a different resource.

Independence from forward-grant revocation MUST NOT bypass an N8 §3.5 full stop.
The adopted Ariadne issuer and commit/dispatch boundaries MUST enforce that
durable run fence for recovery as well as forward effects, across restarts.
Only exact control-plane containment and audit operations remain available;
full-stop authority MUST NOT authorize workload compensation. Requests already
accepted outside the capsule MUST retain their uncertain disposition until
reconciled under the N2 checkpoint delta §11, not be silently retried.

Before a trial's first effect, the runtime MUST independently approve and retain
the bounded recovery plan required by N7 §5.5. This approval MUST NOT be an
execution grant, a wildcard scope, or reuse of forward authority.
Immediately before each recovery effect, the runtime MUST read fresh provider
preconditions and prove affected resource identities.
It MUST then obtain a current allowing decision and matching exact grant.
A Deployment restore MUST bind its fresh resource version;
cleanup of a newly created Job MUST bind its proven UID. These provider values
need not exist when the plan is approved, but MUST remain within its target,
operation, ownership, and limit bounds. Missing or refused recovery authority
MUST leave forward effects fenced and retain an unresolved recovery disposition,
even when the pretrial plan was approved.

The runtime MUST verify recovery postconditions against N7 §6.3's original
baseline and recovery bounds. Missing authority or uncertain recovery MUST fail
closed for new forward effects and require retained disposition evidence.
The runtime MUST use registered N3 §3.14 dispositions and N6 §2.8 artifacts;
this profile MUST NOT introduce an unregistered event or artifact type.

This profile MUST NOT authorize production experiments or relax final PR/apply
gates. Candidate verification success MUST remain required for permanent apply,
not for an otherwise admitted temporary trial intended to obtain that result.

### 1.6 OPSV permanent policy apply

Permanent policy mutation under N7 §7.3 MUST use the distinct
`:effect/policy-apply` class on the adopted Ariadne path.
Generic deploy, trial, load-test, and PR-creation grants MUST NOT authorize it.
This class MUST NOT authorize those effects or grant an exception to N8.
The default in N7 §5.3 remains `:recommend-only`.

Before an apply mutation, N7 §5.4 MUST allow apply for the exact candidate.
The durable proposal and matching grant MUST bind the workflow, candidate
hash, and corresponding N6 evidence-bundle ID.
Both MUST pin the successful verification report by reference and digest.
They MUST bind the exact operation, target environment, resource identities,
and current provider preconditions.
They MUST also bind the canonical payload hash, verified rollback-plan
reference and digest, and declared postconditions.
The report MUST be retained before grant issuance. The final N6 bundle MAY be
sealed later, so that it can include apply and rollback outcomes.

The issuer and commit path MUST check current authority and the N8 fence.
Grants MUST be time-bounded, revocable, non-delegable, and scoped to one effect.
A change to any bound value MUST invalidate that effect approval.
The provider result and the declared postconditions MUST be checked separately.
An unknown outcome MUST be reconciled before any potential duplicate effect.

The verified rollback plan MUST bind the retained original target state and
the bounds for restoring and verifying that state. Plan approval MUST NOT
grant permission to execute rollback. A rollback MUST use a distinct
operation of `:effect/policy-apply`, its own durable proposal and transaction,
and a separate current allowing decision and exact grant. That grant MUST
bind the original apply transaction, the retained plan, the rollback payload,
and fresh provider identities and preconditions. A forward grant MUST NOT
authorize rollback, and a rollback grant MUST NOT authorize forward apply.

When required rollback is forbidden by N8 or lacks separate authority,
the runtime MUST retain unresolved rollback evidence without a workload write.
An N8 §3.5 full stop MUST prohibit both operations, including after restart.
The runtime MUST use registered N3 events and N6 evidence for the dispositions.

---

### 1.7 SDLC publication

Every branch push and PR creation by the software factory MUST use §1.1, including requests from
the CLI, capsules, monitors and repair loops. Local execution MUST NOT publish. A subsequent PR
body update requires its own authorization. The trusted controller MUST check N4 policy and issue
a separate single-use, nondelegable grant for each exact operation. Pin the resolved repository,
remote, destination ref, commit and force policy for push. For PR creation pin the repository,
base and head refs, head revision, payload and governance digests. Dispatch the durable proposal
only after rechecking the grant, envelope, target, payload, current attempt and fence.
Missing run identity, an unenforced marker or a changed binding MUST yield zero provider writes.
Only the controller MAY hold publication credentials. Match independent provider observations to
the proposal before reporting success. Reconcile unknown outcomes before any new attempt.
Retain N6 §2.16 evidence. OPSV remains subject to its additional N7 restrictions.

## 2. Operational Intent (Informative Legacy Design Input)

### 2.1 Intent Model

Agents express **intent**, not direct tool commands. Intent describes the desired
outcome, target, scope, and constraints. The orchestrator (or a meta-agent advising
the orchestrator) compiles intent into a verified action graph.

```clojure
{:intent/id            uuid       ; REQUIRED: unique identifier
 :intent/objective     string     ; REQUIRED: what the agent wants to achieve
 :intent/environment   keyword    ; REQUIRED: :dev :staging :prod
 :intent/target
 {:target/service     string     ; REQUIRED: target service or resource
  :target/region      string     ; OPTIONAL: infrastructure region
  :target/namespace   string}    ; OPTIONAL: e.g. Kubernetes namespace
 :intent/allowed-actions  [keyword]  ; REQUIRED: actions the agent requests
 :intent/forbidden-actions [keyword] ; OPTIONAL: explicit exclusions
 :intent/evidence     map        ; REQUIRED: supporting data for the action
 :intent/rollback     map        ; REQUIRED for Class B/C: recovery plan
 :intent/max-blast-radius map    ; OPTIONAL: self-declared scope limits
 :intent/workflow-id  uuid       ; REQUIRED: enclosing workflow
 :intent/phase        keyword    ; REQUIRED: current workflow phase
 :intent/created-at   inst}      ; REQUIRED
```

### 2.2 Operational IR

Verified intent is compiled into **Operational IR** — the canonical representation
of what will execute.

```clojure
{:oir/id               uuid
 :oir/intent-id        uuid       ; REQUIRED: source intent
 :oir/action-class     keyword    ; REQUIRED: resolved class (§3)
 :oir/actions
 [{:action/tool-id    keyword    ; REQUIRED: tool registry ID
   :action/verb       keyword    ; REQUIRED: specific operation
   :action/args       map        ; REQUIRED: resolved arguments
   :action/class      keyword    ; REQUIRED: action class from tool registry
   :action/rollback   map}]      ; REQUIRED for B/C: per-action rollback
 :oir/risk-score       double     ; REQUIRED: 0.0–1.0
 :oir/approval-mode    keyword    ; REQUIRED: :autonomous :require-approval :deny
 :oir/validation       map        ; REQUIRED: validation artifacts (§5)
 :oir/policy-result    map        ; REQUIRED: policy evaluation outcome (§4.2)
 :oir/compiled-at      inst}
```

The OIR `action-class` is the **maximum** class across all constituent actions.
An OIR containing one Class C action and three Class A actions is classified Class C.

---

## 3. Action Classification

### 3.1 Action Classes

| Class | Name | Reversibility | Autonomous Execution | Examples |
|-------|------|--------------|---------------------|----------|
| A | Observational | N/A (read-only) | Within authorized scope | logs, metrics, describe, list |
| B | Ephemeral Reversible | Auto-rollback exists | Allowed when rollback verified | restart pod, requeue job, bounded scale |
| C | Persistent Rollbackable | Manual rollback possible | Policy evaluation + possible approval | deployment rollout, feature flag, config change |
| D | Destructive Stateful | Difficult/impossible | Human approval REQUIRED | database deletion, storage removal |
| E | Irreversible | No recovery | Autonomous execution PROHIBITED | backup deletion, key destruction, IAM root changes |

### 3.2 Classification Ownership

Action classification MUST be a property of the **tool definition**, not the agent's
intent.

The tool registry schema (N1 §2.3, `tool-registry` component) MUST be extended with:

```clojure
;; Extension to ToolConfig schema
{:tool/action-class    keyword    ; REQUIRED: :A :B :C :D :E (default class)
 :tool/verb-classes               ; OPTIONAL: per-verb overrides
 {:verb/describe  :A
  :verb/scale     :B
  :verb/rollout   :C
  :verb/delete    :D}
 :tool/crown-jewel-interactions   ; OPTIONAL: crown jewel resource types affected
 #{:backup :encryption-keys :iam :audit-logs}}
```

**Classification rules (normative):**

1. Tool authors MUST declare `:tool/action-class` for every registered tool.
2. Reject new registrations without a valid class. At invocation an unclassified legacy tool MUST
   default to D. Unknown tools remain denied. B+ means any class from B through E.
3. Agents MUST NOT reclassify actions. The orchestrator MUST reject intent where
   requested actions exceed the tool-declared class.
4. Per-verb overrides (`:tool/verb-classes`) allow a single tool to expose both
   read and write operations with appropriate classification.

The runtime MUST resolve the actual verb and target before granting authority. Unresolved targets
MUST block dispatch. Apply the strictest resolved class across composite operations, including
indirect effects on §8 protected assets. A grant MUST NOT override a prohibition or substitute for
required human approval. These rules apply to Ariadne proposals independently of legacy IR.

### 3.3 Class Determination for Composite Actions

When an OIR contains multiple actions:

1. The OIR class is the **maximum** class across all actions (A < B < C < D < E).
2. If any action is Class E, the entire OIR is Class E (prohibited).
3. If any action is Class D, the entire OIR requires human approval regardless of
   other actions.

### 3.4 Operational Semantics

The tool registry schema MUST be extended with distributed-systems operational properties.
These properties govern how the runtime handles tool invocations as unreliable
distributed calls.

```clojure
;; Extension to ToolConfig schema (alongside :tool/action-class from §3.2)
{:tool/operational
 {:op/timeout-ms        long      ; REQUIRED: max execution time (default 30000)

  :op/retry-policy                ; OPTIONAL: retry configuration
  {:retry/max-attempts  int       ; REQUIRED: max retries (default 0 = no retry)
   :retry/backoff       keyword   ; REQUIRED: :none | :linear | :exponential
   :retry/base-delay-ms long      ; REQUIRED when backoff != :none (default 1000)
   :retry/max-delay-ms  long      ; OPTIONAL: cap on backoff delay (default 30000)
   :retry/jitter?       boolean   ; OPTIONAL: add randomized jitter (default true)
   :retry/retryable-classes       ; OPTIONAL: failure classes that trigger retry
   [keyword]}                     ;   default: [:failure.class/external :failure.class/timeout]

  :op/circuit-breaker             ; OPTIONAL: circuit breaker configuration
  {:cb/failure-threshold int      ; REQUIRED: consecutive failures before open (default 5)
   :cb/reset-timeout-ms  long    ; REQUIRED: time before half-open (default 60000)
   :cb/half-open-permits  int}   ; OPTIONAL: requests allowed in half-open (default 1)

  :op/concurrency                 ; OPTIONAL: concurrency limits
  {:conc/max-parallel   int      ; OPTIONAL: max concurrent invocations of this tool
   :conc/semaphore-key  string}  ; OPTIONAL: shared semaphore name across tools

  :op/fallback                    ; OPTIONAL: fallback on failure
  {:fallback/tool-id    keyword  ; OPTIONAL: alternative tool to invoke on failure
   :fallback/conditions [keyword]}}} ; OPTIONAL: failure classes triggering fallback
                                     ;   default: all non-retryable failures
```

**Operational semantics requirements:**

1. Every tool MUST declare `:op/timeout-ms`. Tools without an explicit timeout MUST
   default to 30000ms.
2. Tools with `:tool/type :external` or `:mcp` SHOULD declare a retry policy.
3. Retries MUST only be attempted for failure classes listed in `:retry/retryable-classes`.
   By default, only `:failure.class/external` and `:failure.class/timeout` are retryable.
4. Retries MUST NOT be attempted for Class D/E actions (safety-critical; retry could cause
   duplicate side effects).
5. When `:retry/jitter?` is true, implementations MUST add randomized jitter (up to 25%
   of the delay) to prevent thundering herd on shared tools.

### 3.5 Tool Health Tracking

Implementations SHOULD maintain per-tool health state to enable circuit-breaker behavior
and operational visibility.

```clojure
{:health/tool-id        keyword   ; REQUIRED: tool identifier
 :health/status         keyword   ; REQUIRED: :healthy | :degraded | :circuit-open | :unavailable
 :health/success-count  long      ; REQUIRED: successes in current window
 :health/failure-count  long      ; REQUIRED: failures in current window
 :health/last-success   inst      ; OPTIONAL: timestamp of last successful invocation
 :health/last-failure   inst      ; OPTIONAL: timestamp of last failure
 :health/circuit-state  keyword   ; OPTIONAL: :closed | :open | :half-open
 :health/computed-at    inst}     ; REQUIRED
```

**Health tracking requirements:**

1. Health state transitions MUST emit `:tool/health-changed` events to the event stream
   (N3).
2. When a tool's circuit breaker is open:
   - Class A (observational) invocations SHOULD attempt the fallback tool if configured,
     or return a cached/stale result if available.
   - Class B+ invocations MUST fail immediately with `:failure/class :failure.class/external`
     and `:failure-reason "circuit breaker open"`.
3. Circuit breaker transitions from `:closed` → `:open` SHOULD be logged as warnings
   in the operator console (N5).
4. When safe-mode is active (N8 §3.4), all circuit breakers for Class B+ tools MUST be
   forced to `:open`.

N7 staging-trial compensation MUST use the separately authorized recovery path
in §1.5 and N8 §3.4.2, not reopen these general-purpose mutation circuits.

---

## 4. Verification Pipeline

### 4.1 Required Verifiers

Every Operational Intent MUST pass through three required verification stages:

#### 4.1.1 Target Resolver

Determines the exact resources affected by the intent.

- MUST resolve symbolic targets (e.g., "payments-api") to concrete resource identifiers
  (e.g., specific pod names, deployment ARNs)
- MUST fail verification if target cannot be resolved
- MUST enumerate all resources in the blast radius

#### 4.1.2 Policy Evaluator

Evaluates the Operational IR against active policy packs (N4).

- MUST use the existing policy pack evaluation engine
- MUST consider: environment, action class, resource tags, rollback availability,
  crown jewel intersections, risk score
- Returns one of: `:allow`, `:allow-with-constraints`, `:require-approval`, `:deny`,
  `:quarantine`

Policy evaluation for tool execution uses the same `PackManifest`, `Rule`, and
`RuleEnforcementConfig` schemas from `policy-pack/schema.clj`. Tool execution policies
are policy packs with `:rule/applies-to` targeting action classes and tool IDs rather
than file globs and task types.

```clojure
;; Example: tool execution policy rule
{:rule/id          :ops/no-prod-delete
 :rule/title       "No autonomous production deletions"
 :rule/description "Class D/E actions in production require human approval"
 :rule/severity    :critical
 :rule/category    "operational-safety"
 :rule/applies-to
 {:action-classes  #{:D :E}
  :environments    #{:prod}
  :phases          #{:implement :remediate}}
 :rule/detection   {:type :action-classification}
 :rule/enforcement {:action   :hard-halt
                    :message  "Destructive actions in production require approval"
                    :approvers [:human :security]}}
```

#### 4.1.3 Rollback Verifier

Confirms a viable recovery path exists for Class B and C actions.

- MUST verify the declared rollback action is itself a valid tool invocation
- MUST verify the rollback action has equal or lower action class than the
  forward action
- MUST fail verification for Class B/C actions without a verified rollback
- Class A actions do not require rollback verification
- Class D/E actions require human-supplied rollback plans

### 4.2 Verification Adapter Hooks

Implementations MAY register additional verifiers via an adapter interface:

```clojure
(defprotocol VerificationAdapter
  (verify [adapter operational-ir context]
    "Evaluate the OIR and return verification result.
     Returns {:verified? bool :findings [...] :confidence double}"))
```

Example additional verifiers (not required for conformance):

- **Blast Radius Analyzer** — computes dependency closure and impact scope
- **Simulation Executor** — runs dry-run or plan simulations
- **Adversarial Reviewer** — LLM-based edge case detection

If any registered verifier returns `{:verified? false}`, execution MUST halt.

### 4.3 Verification Pipeline Sequence

```text
Operational Intent
     │
     ▼
Target Resolver ──── fail? ──► DENY
     │
     ▼
Policy Evaluator ─── deny? ──► DENY
     │               approval? ──► AWAIT APPROVAL
     ▼
Rollback Verifier ── fail? ──► DENY (Class B/C)
     │
     ▼
[Adapter Hooks] ──── fail? ──► DENY
     │
     ▼
Validation (§5)
     │
     ▼
Capability Issuance (§6)
```

---

## 5. Validation Requirements

### 5.1 Required Validation

All Operational IRs MUST undergo static analysis. Higher-risk actions require
additional validation.

#### 5.1.1 Static Analysis (REQUIRED — all classes)

Structural analysis of the Operational IR.

Checks MUST include:

- Resource target resolution validity
- Action classification correctness (matches tool registry)
- Policy compliance (no rule violations)
- Forbidden action intersection (intent excludes are honored)
- Crown jewel intersection detection (§8)
- Rollback presence for Class B/C

#### 5.1.2 Provider Dry-Run (REQUIRED — Class C and above)

Uses provider tooling to preview operations before execution.

- Kubernetes: `--dry-run=server`
- Terraform: `terraform plan`
- AWS: CloudFormation change sets
- Docker: build simulation

Dry-run MUST verify:

- No unexpected resource mutations
- No dependency breakage
- Blast radius within declared limits

Provider dry-run is the primary validation mechanism. The system leverages provider
tooling that already models the world rather than building a parallel world model.

### 5.2 Validation Policy

Validation requirements are determined by action class and environment:

| Action Class | Environment | Required Validation |
|-------------|-------------|-------------------|
| A | Any | Static analysis |
| B | dev/staging | Static analysis |
| B | prod | Static analysis + provider dry-run |
| C | Any | Static analysis + provider dry-run |
| D | Any | Static analysis + provider dry-run + human review |
| E | Any | PROHIBITED (autonomous execution denied) |

### 5.3 Extended Validation Adapter Interface

Implementations MAY support additional validation strategies via adapters.
See I-VALIDATION-STRATEGIES for guidance on:

- Formal model verification (TLA+, Quint)
- Ephemeral environment rehearsal (e.g., Shipyard)
- Synthetic data rehearsal (e.g., Tonic)
- Bounded canary execution

```clojure
(defprotocol ValidationAdapter
  (validate [adapter operational-ir context]
    "Execute validation and return result.
     Returns {:validated? bool :confidence double :artifacts [...]}"))

(defprotocol EnvironmentAdapter
  (create-environment [adapter spec]
    "Provision an ephemeral environment for rehearsal.
     Returns {:environment-id string :endpoints map :ttl-seconds int}")
  (execute-in-environment [adapter env-id operational-ir]
    "Run the OIR in the ephemeral environment.
     Returns {:result map :observations [...] :artifacts [...]}")
  (destroy-environment [adapter env-id]
    "Tear down the ephemeral environment."))
```

These adapters are registered as tools in the tool registry with type `:external`
or `:mcp`. Third-party platforms like Shipyard provide validation capabilities
through tools registered and invoked under the standard tool contract.

### 5.4 Validation Artifacts

Validation produces artifacts attached to the Operational IR and stored in the
audit ledger (N6).

```clojure
{:validation/id        uuid
 :validation/oir-id    uuid       ; REQUIRED: which OIR was validated
 :validation/methods   [keyword]  ; REQUIRED: :static-analysis :provider-dry-run etc.
 :validation/confidence double    ; REQUIRED: 0.0–1.0
 :validation/risk       double    ; REQUIRED: 0.0–1.0
 :validation/status     keyword   ; REQUIRED: :approved :denied :requires-approval
 :validation/findings   [map]     ; REQUIRED: issues found (may be empty)
 :validation/artifacts  [map]     ; OPTIONAL: dry-run output, simulation results
 :validation/validated-at inst}
```

---

## 6. Capability Model (Informative Legacy Design Input)

### 6.1 Capability Structure

Capabilities represent **temporary, bounded authority** granted for a specific
operation. Agents never receive long-lived credentials.

```clojure
{:capability/id        string     ; REQUIRED: unique identifier
 :capability/oir-id    uuid       ; REQUIRED: the OIR this capability serves
 :capability/resource  map        ; REQUIRED: scoped resource target
 :capability/verbs     [keyword]  ; REQUIRED: permitted operations
 :capability/limits    map        ; OPTIONAL: parameter bounds
 :capability/ttl-seconds int      ; REQUIRED: maximum lifetime
 :capability/policy-bindings [map] ; REQUIRED: policy rules that authorized this
 :capability/revocation-handle string ; REQUIRED: for immediate revocation
 :capability/issued-at  inst
 :capability/expires-at inst}
```

Example:

```clojure
{:capability/id "cap-2026-03-06-a1b2c3"
 :capability/oir-id #uuid "..."
 :capability/resource {:service "payments-api" :namespace "production"}
 :capability/verbs [:scale]
 :capability/limits {:replicas [3 6]}   ;; scale between 3 and 6 only
 :capability/ttl-seconds 90
 :capability/policy-bindings [{:rule/id :ops/bounded-scaling}]
 :capability/revocation-handle "rev-a1b2c3"
 :capability/issued-at #inst "2026-03-06T12:00:00Z"
 :capability/expires-at #inst "2026-03-06T12:01:30Z"}
```

### 6.2 Capability Lifecycle

```text
REQUEST ──► VALIDATE ──► ISSUE ──► EXECUTE ──► EXPIRE
                                      │
                                   REVOKE (at any point after issuance)
```

1. **Request** — orchestrator requests capability based on approved OIR
2. **Validate** — capability broker confirms OIR is approved and policy allows issuance
3. **Issue** — scoped credentials generated; TTL clock starts
4. **Execute** — capsule uses capability (§7)
5. **Expire** — automatic on TTL; credentials invalidated
6. **Revoke** — immediate termination by policy engine, operator, or anomaly detection

### 6.3 Capability Broker

The Capability Broker is a component that issues capabilities after policy approval.

Implementations MUST:

1. Never issue capabilities exceeding permissions granted by policy evaluation
2. Enforce TTL — capabilities MUST auto-expire
3. Generate scoped credentials that are valid only for the declared resource and verbs
4. Track all active capabilities for revocation
5. Attach policy bindings showing which rules authorized issuance
6. Log all issuance and revocation events to the audit ledger

### 6.4 Revocation

Capabilities MAY be revoked by:

- Policy engine (rule violation detected during execution)
- Human operator (manual intervention)
- Anomaly detection (unexpected behavior observed)
- Postcondition failure (§9)
- Timeout (TTL exceeded)

Revocation MUST immediately terminate any active execution capsule using
the revoked capability.

---

## 7. Execution Capsules

### 7.1 Capsule Model

All tool operations with action class B or higher MUST execute inside capsules.
Class A (observational) operations MAY execute in capsules; implementations SHOULD
make this configurable for compliance use cases where full audit trails are required.

Capsules provide:

- Sandboxed runtime environment
- Scoped credentials (from capability)
- Restricted filesystem access
- Restricted network access
- Execution time limits
- Full audit logging

Capsules are destroyed after execution completes (success or failure).

### 7.2 Capsule Isolation Requirements

Implementations MUST enforce:

**Filesystem:**

- Capsule has access to: workspace directory, temporary storage, read-only system tools
- Capsule MUST NOT have access to: host filesystem, other capsules, credential stores

**Network:**

- Capsule may connect to: declared target service, telemetry endpoints
- Capsule MUST NOT connect to: undeclared services, external networks (unless explicitly
  in capability scope)

**Commands:**

- Capsule may execute: tools declared in capability verbs
- Capsule MUST NOT execute: undeclared tools, shell escapes, privilege escalation

**Time:**

- Capsule MUST enforce execution time limit from capability TTL
- Capsule MUST self-terminate when TTL expires

### 7.3 Capsule Implementation Strategies

Implementations MAY use any isolation mechanism that satisfies §7.2:

- Container isolation (Docker, Podman)
- Virtual machine isolation
- Process isolation with seccomp/AppArmor
- WASM sandboxing
- Cloud function isolation (Lambda, Cloud Run)

The choice of isolation mechanism is an implementation detail, not a normative
requirement, as long as the isolation properties in §7.2 are satisfied.

### 7.4 Tool Response Validation

All tool results crossing the capsule boundary MUST undergo trust boundary validation
per N1 §5.7 before entering agent context.

**Validation requirements:**

1. If the tool declares an output schema in the tool registry, the response MUST be
   validated against that schema. Schema validation failures MUST emit a
   `:tool/response-validation-failed` event and MUST NOT propagate the invalid response
   to the agent.
2. All tool responses MUST be sanitized for injection patterns (e.g., prompt injection
   embedded in tool output) before injection into agent context. Sanitization SHOULD
   use the same detection mechanisms as the ingestion boundary (N1 §5.7.2, TB-INV-3).
3. Tool responses containing timestamps MUST be normalized to UTC `inst` values per
   N1 §5.7.2, TB-INV-4.
4. Failed validations MUST record a boundary crossing record (N1 §5.7.3) with
   `:boundary/status :rejected` and include the validation findings.
5. The agent MUST receive an explicit error signal when a tool response is rejected,
   enabling the inner loop to attempt repair or retry.

---

## 8. Crown Jewel Protection

### 8.1 Crown Jewel Registry

Certain resources require elevated protection. Organizations declare **crown jewels**
— resources whose compromise would cause catastrophic damage.

```clojure
{:crown-jewel/id       string
 :crown-jewel/type     keyword    ; REQUIRED: :backup :encryption-keys :iam
                                  ;           :audit-logs :secrets-manager
                                  ;           :primary-database :recovery-plane
 :crown-jewel/resource map        ; REQUIRED: resource identifier
 :crown-jewel/protection-class keyword ; REQUIRED: :critical :high
 :crown-jewel/paired-with [string]}    ; OPTIONAL: related crown jewels
                                       ;   (e.g., primary ↔ backup pair)
```

### 8.2 Crown Jewel Invariants

The system MUST enforce:

1. **Separation of authority:** A single capability MUST NOT grant access to both
   a primary system and its recovery plane (e.g., database and its backups).
2. **Elevated validation:** Any OIR intersecting crown jewel resources MUST undergo
   the maximum validation level for its class, plus human approval regardless of class.
3. **No autonomous mutation:** Crown jewel resources MUST NOT be mutated by autonomous
   agent action. Human approval is always required.
4. **Transitive protection:** If resource A is a crown jewel and resource B's failure
   would compromise resource A, then resource B inherits crown jewel protection.

### 8.3 Crown Jewel Detection

During verification (§4), the Target Resolver MUST check resolved resources against
the Crown Jewel Registry.

- If intersection detected: verification result MUST include
  `{:crown-jewel-intersection true :crown-jewels [...]}`
- Policy evaluation MUST treat crown jewel intersection as `:require-approval`
  at minimum, regardless of action class

### 8.4 Enforcement Mechanics

Crown jewel checks are implemented as policy pack rules (N4).

```clojure
{:rule/id          :crown/no-dual-authority
 :rule/title       "No dual primary/recovery authority"
 :rule/description "A capability must not span primary and recovery systems"
 :rule/severity    :critical
 :rule/category    "crown-jewel-protection"
 :rule/applies-to  {:crown-jewel-types #{:primary-database :backup
                                          :encryption-keys :recovery-plane}}
 :rule/detection   {:type :action-classification
                    :custom-fn 'ai.miniforge.policy-pack.crown/detect-dual-authority}
 :rule/enforcement {:action    :hard-halt
                    :message   "Cannot hold authority over primary and recovery systems"
                    :approvers [:security]}}
```

---

## 9. Postcondition Monitoring

### 9.1 Postcondition Model

Every executed action MUST attach postcondition observers that verify expected outcomes.

```clojure
{:postcondition/action-id  uuid     ; REQUIRED: which action to observe
 :postcondition/expectations
 [{:metric    string                 ; REQUIRED: what to measure
   :condition keyword                ; REQUIRED: :lt :gt :eq :within
   :threshold any                    ; REQUIRED: target value
   :tolerance any}]                  ; OPTIONAL: acceptable variance
 :postcondition/timeout-seconds int  ; REQUIRED: how long to observe
 :postcondition/on-failure     keyword ; REQUIRED: :rollback :alert :escalate
 :postcondition/rollback-ref   map}    ; REQUIRED if on-failure is :rollback
```

Example:

```clojure
{:postcondition/action-id #uuid "..."
 :postcondition/expectations
 [{:metric "error_rate" :condition :lt :threshold 0.02}
  {:metric "p99_latency_ms" :condition :lt :threshold 500}]
 :postcondition/timeout-seconds 300
 :postcondition/on-failure :rollback
 :postcondition/rollback-ref {:action/tool-id :k8s/deployment
                               :action/verb :rollback}}
```

### 9.2 Postcondition Requirements

Implementations MUST:

1. Attach postconditions to every Class B and C action
2. Monitor postconditions for the declared timeout period
3. Trigger rollback automatically when postconditions fail and `:on-failure` is
   `:rollback`
4. Emit postcondition events to the event stream (N3)
5. Record postcondition results in the audit ledger (N6)

---

## 10. Safety Invariants

The following invariants MUST be enforced by the system. Violation of any invariant
MUST halt execution immediately.

| ID | Invariant |
|----|-----------|
| SI-1 | No autonomous Class D/E operations in production environments |
| SI-2 | No single capability may span a primary system and its recovery plane |
| SI-3 | No wildcard resource mutation (actions MUST target specific resources) |
| SI-4 | No Class B/C execution without a verified rollback path |
| SI-5 | No modification of identity or audit systems by autonomous agents |
| SI-6 | No execution without validated Operational IR |
| SI-7 | No capability issuance without policy evaluation |
| SI-8 | No capsule execution beyond capability TTL |
| SI-9 | No credential persistence beyond capsule lifetime |
| SI-10 | Revocation MUST terminate execution within 5 seconds |

---

## 11. External System Integration

### 11.1 Tool Integration Model

External systems integrate with governed execution as **tools** registered in the
tool registry (N1 §2.3). This includes:

- Infrastructure providers (Kubernetes, AWS, Terraform)
- Validation platforms (Shipyard, Tonic)
- Monitoring systems (Datadog, Prometheus)
- MCP servers providing operational capabilities

### 11.2 MCP and SaaS Platform Integration

Third-party platforms integrate through the tool registry as `:mcp` or `:external`
tool types. Their capabilities can extend beyond simple invocation, including
ephemeral environments (Shipyard), synthetic data generation (Tonic), and SaaS workflows.

```clojure
;; Example: Shipyard as an external validation tool
{:tool/id          :shipyard/environments
 :tool/type        :mcp
 :tool/name        "Shipyard Environment Manager"
 :tool/description "Provisions ephemeral environments for workflow rehearsal"
 :tool/action-class :B            ;; environment creation is ephemeral/reversible
 :tool/verb-classes
 {:verb/create-environment  :B
  :verb/deploy-to-environment :B
  :verb/execute-workflow    :B    ;; rehearsal, not production
  :verb/destroy-environment :A}   ;; cleanup is observational
 :tool/config
 {:mcp/command ["npx" "@shipyard/mcp-server"]
  :mcp/transport :stdio}
 :tool/capabilities #{:validation/ephemeral-environment}
 :tool/tags #{:validation :environment :rehearsal}}
```

The key distinction: **capabilities** are what the system can do (ephemeral environment
provisioning, synthetic data generation). **Tools** are the specific integrations that
provide those capabilities. A capability like `:validation/ephemeral-environment` may
be fulfilled by Shipyard, by an internal environment system, or by a custom MCP server.

Implementations SHOULD:

1. Register third-party platforms as tools with appropriate action classes
2. Use tool capabilities to match validation requirements to available providers
3. Allow multiple tools to provide the same capability (swappable backends)
4. Apply the same verification pipeline to validation tool invocations (recursion
   is bounded: validation tools are Class A/B, so their own validation is lightweight)

### 11.3 Adapter Registration

Validation and environment adapters (§5.3) register through the tool registry:

```clojure
;; Tool with adapter protocol implementation
{:tool/id          :shipyard/validation-adapter
 :tool/type        :external
 :tool/name        "Shipyard Validation Adapter"
 :tool/action-class :B
 :tool/config
 {:external/command ["shipyard" "validate"]
  :external/timeout-ms 300000}
 :tool/capabilities #{:validation/ephemeral-environment
                      :validation/integration-test}
 :tool/metadata
 {:adapter/protocols [:ValidationAdapter :EnvironmentAdapter]
  :adapter/supported-environments [:kubernetes :docker-compose]}}
```

---

## 12. Audit Integration

### 12.1 Audit Events

All governed execution operations MUST be observable on the event stream (N3)
and MUST produce evidence for evidence bundles (N6).

**None of the event types in the table below is registered in N3 §6.** Under
N3 §6 an implementation MUST NOT emit an unregistered `:event/type`, so the
table cannot be read as a list of events to emit. It is retained as an
informative record of the intended observation points, and this section states
the conformant path explicitly:

- Governed execution is observed today through the DecisionEnvelope,
  ExecutionGrant, and EffectTransaction identifiers carried on registered
  event types, correlated per §12.2.
- Adding any row below to the emitted surface requires an **N3 amendment first**.
  Before emission, the type needs an N3 §6 registry entry, N3 §3 schema, and
  N3 §4.1 emission point (N3 §6.1).

The previous framing — "MUST emit events" immediately above a note saying
implementations MUST NOT emit them — could not be satisfied either way.

_Informative. Not an emission list; see above._

| Event (unregistered) | Trigger | Data |
|----------------------|---------|------|
| `:intent/created` | Agent expresses intent | Intent structure |
| `:intent/compiled` | OIR generated from intent | OIR structure |
| `:verification/started` | Verification pipeline begins | OIR ID, verifiers |
| `:verification/completed` | All verifiers pass | Results, findings |
| `:verification/failed` | Any verifier fails | Failure details |
| `:validation/completed` | Validation artifacts produced | Validation result |
| `:capability/issued` | Capability broker issues credential | Capability (redacted) |
| `:capability/revoked` | Capability revoked | Reason, revocation source |
| `:capsule/started` | Execution capsule created | Capsule ID, tool, args |
| `:capsule/completed` | Capsule execution finished | Result, duration |
| `:capsule/terminated` | Capsule killed (revocation/TTL) | Reason |
| `:postcondition/passed` | Postcondition check succeeds | Metrics observed |
| `:postcondition/failed` | Postcondition check fails | Expected vs actual |
| `:rollback/triggered` | Rollback initiated | Trigger reason |
| `:rollback/completed` | Rollback finished | Success/failure |

### 12.2 Evidence Bundle Integration

Governed execution MUST be recorded in the workflow's evidence bundle. The
correlation set — `:effect-id`, `:grant-id`, `:envelope-id` — uses N6's existing
evidence, making execution traceable from its bundle.

The richer artifact below is **not yet producible**. N6 §3.1.1 enumerates
artifact types and `:governed-execution` is absent from it, so emitting it
would be non-conformant. Registering it in N6 §3.1.1 is a prerequisite, as in
§12.1. N6 owns the evidence schema; a new artifact type requires an N6 amendment
first. The shape is retained as the proposed content of that
amendment, not as a requirement of this spec.

Redaction of any credential-bearing field follows N3 §8 as inherited by N6
§7.2; this spec does not define a separate redaction rule.

_Proposed N6 §3.1.1 artifact type. Not emittable until registered there._

```clojure
{:evidence/type            :governed-execution
 :evidence/effect-id       uuid
 :evidence/grant-id        uuid
 :evidence/envelope-id     uuid
 :evidence/action-class    keyword
 :evidence/validation      map
 :evidence/effect-result   map
 :evidence/postconditions  [map]
 :evidence/duration-ms     long
 :evidence/timestamp       inst}
```

---

## 13. Conformance Requirements

Workflow-effect qualification MUST cover cross-run and cross-attempt grant/envelope substitution, stale generation,
revoked authority, rollback to an older signed record and restart after full stop. Refusal MUST precede actuation.

### 13.1 Tool Registration

| ID | Level | Requirement |
|----|-------|-------------|
| N10.TR.1 | MUST | Every registered tool MUST declare `:tool/action-class` |
| N10.TR.2 | MUST | Reject incomplete registrations. Default a legacy registration with no class to D. |
| N10.TR.3 | MUST NOT | Agents MUST NOT reclassify tool actions |

### 13.2 Verification

| ID | Level | Requirement |
|----|-------|-------------|
| N10.VF.1 | MUST | All intents MUST pass target resolution, policy evaluation, and rollback verification |
| N10.VF.2 | MUST | Execution MUST halt if any required verifier fails |
| N10.VF.3 | MUST | Class B/C actions MUST have verified rollback paths |

### 13.3 Validation

| ID | Level | Requirement |
|----|-------|-------------|
| N10.VL.1 | MUST | All OIRs MUST undergo static analysis |
| N10.VL.2 | MUST | Class C and above MUST undergo provider dry-run |
| N10.VL.3 | SHOULD | Implementations SHOULD support the ValidationAdapter interface for extended strategies |

### 13.4 Capabilities (Informative Legacy Design Input)

| ID | Level | Requirement |
|----|-------|-------------|
| N10.CP.1 | MUST | Capabilities MUST be ephemeral with enforced TTL |
| N10.CP.2 | MUST | Capabilities MUST NOT exceed policy-granted permissions |
| N10.CP.3 | MUST | Revocation MUST terminate execution within 5 seconds |
| N10.CP.4 | MUST | Credential material MUST NOT persist beyond capsule lifetime |

### 13.5 Execution

| ID | Level | Requirement |
|----|-------|-------------|
| N10.EX.1 | MUST | Class B+ actions MUST execute in capsules |
| N10.EX.2 | MUST | Capsules MUST enforce filesystem, network, and time isolation |
| N10.EX.3 | MAY | Class A actions MAY execute in capsules (configurable) |

### 13.6 Safety

| ID | Level | Requirement |
|----|-------|-------------|
| N10.SF.1 | MUST | All safety invariants (§10) MUST be enforced |
| N10.SF.2 | MUST | Crown jewel resources MUST NOT be autonomously mutated |
| N10.SF.3 | MUST | Postconditions MUST be attached to Class B/C actions |

### 13.7 Audit

| ID | Level | Requirement |
|----|-------|-------------|
| N10.AU.1 | MUST | All events in §12.1 MUST be emitted to the event stream |
| N10.AU.2 | MUST | Governed execution evidence MUST link to N6 evidence bundles |

### 13.8 Operational Semantics

| ID | Level | Requirement |
|----|-------|-------------|
| N10.OP.1 | MUST | Every tool MUST declare `:op/timeout-ms` (default 30000ms). |
| N10.OP.2 | SHOULD | Tools with `:tool/type :external` or `:mcp` SHOULD declare a retry policy. |
| N10.OP.3 | SHOULD | Implementations SHOULD track per-tool health state and open circuit breakers after threshold failures. |
| N10.OP.4 | MUST | Circuit-breaker state changes MUST emit events to the event stream (N3). |
| N10.OP.5 | SHOULD | Tools SHOULD declare fallback alternatives for graceful degradation. |
| N10.OP.6 | MUST NOT | Class D/E actions MUST NOT be retried automatically. |

### 13.9 Tool Response Validation

| ID | Level | Requirement |
|----|-------|-------------|
| N10.TV.1 | MUST | Tool responses MUST be validated against declared output schema before agent consumption. |
| N10.TV.2 | MUST | Responses failing validation MUST NOT be injected into agent context. |
| N10.TV.3 | MUST | Response validation failures MUST emit events and record boundary crossing records (N1 §5.7.3). |

### 13.10 OPSV Temporary Staging Authority

| ID | Level | Requirement |
|----|-------|-------------|
| N10.OT.1 | MUST | Enforce exact trial and dedicated load-test scopes against durable proposals at commit (§1.5). |
| N10.OT.2 | MUST | Use independent cleanup/recovery authority and verify original-baseline recovery (§1.5). |

Tests MUST reject missing, expired, revoked, foreign-attempt, changed-target,
changed-payload, and cross-class grants before provider mutation (N10.OT.1).
Tests MUST distinguish confirmed, failed, and unknown outcomes, including resource
name reuse and recovery after forward-grant revocation (N10.OT.2).
Tests MUST show that plan approval precedes trial effects but does not authorize recovery.
Exact recovery grants MUST require fresh resource versions or proven provider-assigned identities.
Refused issuance MUST leave forward effects fenced with unresolved recovery evidence (N10.OT.2).

### 13.11 OPSV Permanent Apply Authority

| ID | Level | Requirement |
|----|-------|-------------|
| N10.PA.1 | MUST | Authorize permanent apply only through the exact `:effect/policy-apply` scope after N7 verification and gates (§1.6). |
| N10.PA.2 | MUST | Bind rollback to a separate operation, decision, grant, and transaction within the retained plan and current N8 posture (§1.6). |

Tests MUST reject generic deploy and temporary-effect grants for permanent
apply. Tests MUST reject changed candidate, report, target, precondition,
payload, or rollback-plan bindings before mutation (N10.PA.1).
Tests MUST reject forward/recovery grant substitution and any rollback after
full stop, including after restart. The disposition MUST remain unresolved
when required rollback is not authorized or its outcome is unknown (N10.PA.2).

---

### 13.12 SDLC publication

| ID | Level | Requirement |
|----|-------|-------------|
| N10.PUB.1 | MUST | Test both effects with missing, revoked, mismatched and stopped authority, including after restart (§1.7). |

## 14. Trust Level Progression

Implementations SHOULD support progressive trust levels that gate autonomous
execution permissions. Trust levels are per-workflow, per-environment.

| Level | Name | Permitted Actions | Advancement Criteria |
|-------|------|------------------|---------------------|
| L0 | Observation | Class A only | Default for new workflows |
| L1 | Recommendation | Class A; suggest B/C for human execution | 10+ successful observations |
| L2 | Bounded Execution | Class A/B autonomous; Class C with approval | 25+ successful B actions, 0 rollbacks in last 10 |
| L3 | Controlled Autonomy | Class A/B/C autonomous with postconditions | 50+ successful C actions, <2% rollback rate |
| L4 | Domain Autonomy | Full Class A/B/C; Class D with approval | Organization-specific criteria |

Trust levels map to the unified autonomy model (N1 §5.6): L0→A0, L1→A1, L2→A3,
L3/L4→A4. During safe-mode (N8 §3.4), all trust levels MUST be effectively demoted
to L0 (A0).

Trust levels are informational in OSS. Fleet/Enterprise deployments (future N12)
enforce them via centralized trust registries.

---

## 15. Reference Architecture

```text
Agent
  │
  ▼
Operational Intent (§2)
  │
  ▼
Meta-Agent / Orchestrator Advisory (§4)
  │
  ├──► Target Resolver
  ├──► Policy Evaluator (policy-pack component, N4)
  ├──► Rollback Verifier
  └──► [Adapter Hooks]
  │
  ▼
Validation (§5)
  ├──► Static Analysis (required)
  ├──► Provider Dry-Run (Class C+)
  └──► [Extended: Shipyard, TLA+, etc.]
  │
  ▼
Capability Broker (§6)
  │
  ▼
Execution Capsule (§7)
  │
  ▼
External Tool / MCP Server / SaaS Platform
  │
  ▼
Postcondition Monitoring (§9)
  │
  ▼
Audit Ledger (N3 events + N6 evidence bundles)
```

---

## 16. References

- N1 (Core Architecture): Domain model, tool registry schema, agent protocols
- N3 (Event Stream): Audit event schema and emission
- N4 (Policy Packs): Rule schema, enforcement actions, policy evaluation
- N6 (Evidence & Provenance): Evidence bundle structure, artifact provenance
- N11 (reserved): Capability Broker deep-dive (if needed as separate spec)
- N12 (reserved): Fleet Autonomy Governance (enterprise extension)
- I-VALIDATION-STRATEGIES: Extended validation (TLA+, Shipyard, Tonic, canary)
- I-INCIDENT-DIAGNOSTICS: Example incident response workflow pack

---

## Annex A — Implementation Conformance Status (informative)

This annex is **informative**. It records where the miniforge implementation
diverges from the contract above, as of 2026-08-06.

### A.1 Implemented

**ExecutionGrant** — `components/execution-grant` exists and carries the
grant identity §12.2 correlates on.

### A.2 Specified, Not Implemented

- **Execution capsules (§7).** No capsule component exists. SI-8 (no execution
  beyond capability TTL), SI-9 (no credential persistence beyond capsule
  lifetime), and SI-10 (revocation terminates execution within 5 seconds) have
  no enforcement point. Operators are especially likely to assume SI-10 holds.
- **Crown jewel protection (§8).** No component.
- **Postcondition monitoring (§9).** No component, so `:postcondition/*`
  observation points have neither an emitter nor a registered event type.
- **Audit event types (§12.1).** None of the fifteen types is registered in
  N3 §6, so none may be emitted. Governed execution is currently observable
  only through correlation identifiers on other event types.
- **`:governed-execution` evidence (§12.2).** Not an N6 §3.1.1 artifact type,
  so it cannot be produced conformantly.

### A.3 Structural

**Safety invariants are unenforced.** §10 requires violation of any invariant
to halt execution immediately. With no capsule, no postcondition monitor, and
no crown-jewel component, SI-1 through SI-10 are stated but not checked
anywhere. This is the widest gap in the spec set: the invariants read as
guarantees and are currently assertions.

---

## 17. Glossary

- **Action Class** — Risk category (A-E) assigned to a tool verb by the tool
  registry; determines verification, validation, and approval requirements
- **Capability** — Ephemeral, scoped authority granted for a specific operation;
  TTL-bounded and revocable
- **Capsule** — Isolated execution environment with restricted filesystem, network,
  and time bounds; destroyed after use
- **Crown Jewel** — Resource whose compromise would cause catastrophic damage;
  requires elevated protection and human approval
- **Execution Capsule** — See Capsule
- **Operational IR** — Verified, compiled representation of an operational intent;
  the canonical plan for execution
- **Operational Intent** — Agent's declaration of desired outcome, target, scope,
  and constraints; compiled into Operational IR
- **Postcondition** — Observable expectation attached to an executed action;
  triggers rollback on failure
- **Trust Level** — Progressive autonomy tier (L0-L4) gating which action classes
  a workflow may execute autonomously
- **Verification Pipeline** — Sequence of checks (target resolution, policy
  evaluation, rollback verification) that an intent must pass before execution

---

**Version History:**

- 0.8.0-draft (2027-01-02): Require scoped SDLC publication grants and conservative tool classification.
- 0.7.0-draft (2026-12-12): Bind signed decisions, grants and transactions to workflow identity and current
  attempt (§1.1).

- 0.6.0-draft (2026-12-09): Added the operator-approved permanent policy apply
  class, exact apply bindings, and independent rollback authorization.
- 0.5.2-draft (2026-11-15): Require adopted Ariadne boundaries to honor the
  dominant N8 §3.5 full-stop fence, including recovery effects and restarts.

- 0.5.1-draft (2026-11-06): Clarified operator-approved pretrial recovery-plan
  approval versus just-in-time exact recovery decisions and grants; unknown
  provider identities or preconditions never justify wildcard authority.
- 0.5.0-draft (2026-11-04): Added the operator-approved OPSV staging profile:
  exact temporary deployment and dedicated load-test authority, independent
  cleanup/recovery transactions, and verified original-baseline restoration.
- 0.4.0-draft (2026-08-06): Spec-completion pass. §12.1 required governed
  execution events while forbidding their emission: none of the fifteen types
  was registered in N3 §6. Reframed: the table is
  informative, the conformant path is correlation identifiers on registered
  types, and adding a row is an N3 amendment first (N3 §6.1). §12.2's
  `:governed-execution` evidence shape is likewise not an N6 §3.1.1 artifact
  type; registering it there is a prerequisite to producing it. Redaction
  pointed at N3 §8 rather than left implicit. Annex A records that §10's ten
  safety invariants have no enforcement point — no capsule, postcondition, or
  crown-jewel component exists.

- 0.3.1-draft (2026-08-06): Required commit-time ExecutionGrant scope
  enforcement against the durable effect proposal
- 0.3.0-draft (2026-08-06): Applied the accepted Ariadne adoption profile;
  DecisionEnvelope, ExecutionGrant, and EffectTransaction supersede the
  parallel intent/OIR/capability execution objects
- 0.2.0-draft (2026-03-08): Reliability Nines amendments added operational
  semantics (§3.4), tool health (§3.5), and response validation (§7.4).
  Added the autonomy back-reference (§14) and conformance (§13.8, §13.9).
- 0.1.0-draft (2026-03-06): Initial specification consolidating governed execution,
  capability model, execution capsules, validation, crown jewel protection, and
  external system integration
