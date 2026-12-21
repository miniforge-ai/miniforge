<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): conform work themes and blocker/high work specs to current canon

## Overview

`work/themes.edn` anchors each theme to its canonical specs, and twenty
work specs, nineteen of them blocker or high tier, inherit those anchors.
Both were written against earlier revisions of the canonical specs. This
PR checks them against the current text of N1–N13, N2-delta, and Ariadne
v1.6.1 and corrects what no longer matches. Where the canon is silent or
contradicts itself, the spec now records a canon question instead of
choosing an answer. Each correction cites the clause it follows.

The Mac loop's specs (`workflow-phase-checkpoint-and-resume`,
`workflow-resume-*`, `worktree-persistence-scratch-branch`) are
untouched. No canonical document is edited.

## Motivation

`work-spec-authoring` (Dewey 021) requires every work spec to have a
normative anchor, and most specs get theirs from their theme. Work specs
are an agent's primary context. A ref to a missing file or the wrong
section, or a spec that restates a withdrawn status, an unregistered
event, or a superseded contract, sends the agent to build the wrong
contract.

## Changes in Detail

### Theme anchors (`work/themes.edn`)

#### Refs that no longer resolved

- `:polylith-compliance`: the three `.standards/frameworks/polylith*.mdc`
  refs point at `standards/miniforge/frameworks/`. The standards
  submodule moved there in miniforge-ai/miniforge#975. The header comment
  that cites the authoring rule moves with it.
- `:policy-enforcement`: `specs/normative/N4-delta-policy-compilation-contract.md`
  was reclassified to informative in 2bf49127d and its contracts folded
  into N4 §2.3.2 (Enforceability) and §2.3.3 (Rule Provenance). The
  supporting refs are now those sections, N4 §5.4 (Gate Binding) and
  N13 §4.6 (Compilation obligation, which binds the MDC→pack compiler).
  The informative successor, `I-policy-compilation-contract.md`, says it
  "constrains nothing", so it is not cited.
- `:ariadne-tenancy`: `docs/architecture/ariadne.md` never existed in this
  repo. Ariadne is `docs/architecture/ariadne/tenancy-ownership-access.md`,
  cited at tag `ariadne/v1.6.1` as its `VERSIONING.md` requires. The ref
  keeps §2–§4 and §13.6, and adds the sections the theme's specs depend
  on: §5 (invocation context), §6 (ownership defaults), §9 (migration),
  §11.1–§11.2 (agent principals, delegation). The "registry discipline"
  reading of §13.6 comes from the RFC's contradiction table row 2, which
  the RFC ref now names.
- `:ariadne-tenancy`: the T3 register and tenancy note are in
  `docs/architecture/diagrams/t3-delta.svg`; the README only links to it.

#### Refs that resolved to the wrong section

- `:multi-backend-parity`: cited "N1 §2 capsule agent-agnosticism". N1 §2
  is "Core Domain Model" and N1 never uses the word "agnostic". The
  nearest canonical text is N11 §6 "Agent Invocation Model" (the agent CLI
  runs inside the capsule through an injectable `exec-fn`), now the
  primary ref, with N1 §6.1 "Agent Invocation Protocol" supporting. No
  canonical section states that every agent CLI must meet one contract;
  if that is the intent, it needs a normative home.
- `:polylith-compliance`: N1 §4 is titled "Polylith Component
  Boundaries". The ref now names it and adds N1 §8.4 N1.AR.3–N1.AR.6, the
  conformance rules for interface-only access, independent testability
  and strata.
- `:dogfood-resilience`: N3 §3.17 is "Reliability Metric Events". The
  checkpoint and resume events are §3.21 "Workflow Control & Checkpoint
  Events", the section N2 §2.4 and N2.LC.7 cite.
- `:policy-enforcement`: N4 §2.3.1 is now titled "Severity Levels".

#### Theme text that restated withdrawn canon

- `:policy-enforcement`: ":error -> block" and the completion criterion
  "a rule with :rule/severity :error blocks" use a value N4 §2.3.1 has
  withdrawn ("MUST normalize `:error` → `:high`"). Both now say a
  `:critical` or `:high` violation blocks. "Keyed off :applies-to
  {:phases}" becomes "through N4 §5.4 gate bindings": N4 §2.3 defines
  `:rule/applies-to` as artifact types with a separate `:rule/phase`,
  while N13 §4.1 uses `:rule/applies-to` with `:phases`, so the theme
  should not pick one shape.

#### Not changed

- Refs to other repositories (`thesium-career`, Thesium Codex) are
  cross-repo by design. `:ariadne-grants` and `:ariadne-adoption` still
  cite Ariadne v1.5 in `thesium-career`; this repo now carries v1.6.1, but
  those themes cover no spec in this pass.
- `specs/informative/I-DOGFOOD-RESILIENCE.md` repeats "N3 §3.17" in its
  header. It is a canonical document, so this PR leaves it alone.
- The `:ariadne-tenancy` criterion that attestation fully resolves T3 #2
  stays. miniforge-ai/miniforge#1795 kept #2 half-resolved for one stated
  reason, that a version integer is an assertion and attestation closes
  it, and it postdates the miniforge-control v2 consume that
  `:ariadne-adoption` records. `t3-delta.svg` still says the "Rust mirror
  still drops four keys" pending that consume. That row text dates from
  miniforge-ai/miniforge#1560, before the consume was recorded; whether
  miniforge-control now reads all four keys is outside this repo. The
  diagram is a canonical document, so this PR leaves it alone.

### Work specs

#### Policy and OPSV

- `policy-gate-compiler`: :critical and :high block (N4 §2.3.1).
  Capability check-fns are pure and deterministic (§3.1.1), fail closed
  within the §3.5.2 timeout (§3.5.1), and return §3.3.1 findings.
  Compiled rules carry `:rule/applies-to` (N13 §4.6) and
  `:rule/provenance` (N4 §2.3.3) and keep their enforceability (§2.3.2).
  The semantic-analyzer binding cannot meet §3.1.1; the spec says so.
- `n07-opsv-governed-actuation`:
  - Direct apply needs the whole N7 §5.4 `:apply-allowed` decision,
    including the Actuation Gate allowlist.
  - PR creation needs `:pr-only` or above (§5.3, §5.4); a trial grant
    authorizes neither (§5.5).
  - Rollback targets the original baseline (§6.3).
  - The disposition precedes mutation (N3 §3.14).
  - Postconditions and rollback use N6 §2.8 fields, not the unregistered
    N10 §12.1 events.
  - Full stop leaves rollback unresolved (N7 §7.3, N8 §3.5).
- `n07-opsv-cli-tui-drift`: flags (N5.CLI.3), exit 4 for a gate refusal
  (§8.4.2), TUI progress (§3.2.6), and the drift event's exact keys
  (N3 §3.14).
- `n07-opsv-agent-budgets`: overflow comes from token counts and is
  never retried (N12 §4). A `:recommend-only` run emits a policy diff,
  not a dry run.

#### Ariadne

- `ariadne-run-identity-threading`: a local deployment resolves its
  personal tenant (§5). An agent acts as its own `:agent-instance`
  principal under the spawning tenant (§11.1).
- `ariadne-owned-records`: records carry one owner slot (A2); principal
  and channel go in provenance (§6). Execution artifacts take the acting
  tenant, domain outputs their target's owner. Backfill never rewrites
  an emitted event (N3 §1.1) or an evidence bundle (N6 §1.1, §2.14); a
  sidecar record carries their owner. Events carry an owner only after
  an N3 envelope amendment (§7.1).
- `ariadne-engagement`: export follows ownership (§7); ending an
  engagement leaves records with their owner.
- `ariadne-attested-contracts`: cites §13.6 as the RFC's row 2 reads it,
  and §13.4.

#### Workflow and DAG

- `plan-from-agent-dag-wiring`:
  - A plan that fails the schema or cannot be scheduled is an agent
    error (N2 §2.2), not a gate; N2 §3.2.1 gives planning no gates.
  - No `:workflow/dag-*` type appears in N3, and §6 forbids emitting an
    unregistered type. The tests assert activation directly.
- `workflow-dependency-declarations`:
  - N2 §2.2 statuses for runs: `:blocked` for an unmet dependency,
    `:completed` for success, never `:pending` or `:succeeded`. DAG task
    states stay N2 §13.2's, which start at `:pending`.
  - Intra-DAG dependencies are N2 §13's, satisfied at `:merged`. The
    spec reads the planner's `:task/dependencies`; canon's spelling is
    question 2.
  - Commands are N5 §2.3.2's `mf workflow list` and
    `mf workflow execute`. Its scope named a nonexistent
    `components/workflow-runner`; it now names the CLI's
    `workflow_runner/` and `main.clj`, where those commands and their
    flags live. `--status` is not implemented yet, so the spec adds it.
  - `:blocked` must be a state of the compiled machine (N2 §2.1), so the
    scope adds `components/workflow`: `state-topology` has no `:blocked`
    state and `state-projection` cannot project one. The machine's
    initial state is still named `:pending`, N2 §2.2's withdrawn synonym
    of `:queued`; the spec adds no new use and leaves the rename to
    separate work.
  - The dangling `spec-decomposition-into-dag-workflows` ref is gone.
- `phase-transition-graph-validator`: the graph is the compiled execution
  machine or the definition it compiles from (N2 §2.1, §3.1). Terminals
  are the `:done` phase and states projecting to `:completed`,
  `:failed` or `:cancelled`; escalation is a bounded exit.
- `phase-boundary-contracts`:
  - Compatibility checks each phase against every prior phase's output
    (N2 §4.4); review reads implement's artifacts (N2 §3.2.5).
  - The config keys become `:phase/input-schema`/`:phase/output-schema`,
    since N2 §4.4.1 already uses `:phase/output` for the value.
  - Shipped schemas encode N2 §3.2's per-phase output schemas.
- `pedestal-interceptor-chain`: one N2-delta §1 checkpoint after the
  whole `:leave` fold. No interceptor picks the next phase (N2 §3.1.3).
  The dangling `phase-exit-curator-interceptor` ref is gone.

#### Dogfood resilience

- `agent-stream-watchdog-and-resume`: its events are among N3 Annex A.3's
  non-conformant emissions and need an N3 amendment first.
- `planner-convergence-and-artifact-submission`: the stop reason needs an
  optional N3 §3.1 field (§7.2). The canonical timeline,
  `mf workflow status --events` (N5 §2.3.2), is not implemented, so the
  spec renders the stop reason in `mf events show` and notes that
  `--events` must show it when it lands. A web-cache miss obeys N10 §7.2.
- `dogfood-handoff-redirect-loop`: the machine decides termination
  (N2 §2.1, §3.1.3). The failure follows N2 §4.3 through N3-registered
  events: phase-completed with `:phase/outcome :failure`, then
  `workflow/failed`.
- `spec-kanban-thrown-run`: the manifest moves only through
  `record-spec-path!`, which keeps the hash and holds the lock
  (N2-delta §1, §2).
- `tech-registry-doctor-repo-scoped-bootstrap`: `--json` (N5.CLI.3),
  §8.4.2 exit codes, and the gate also covers `mf workflow execute`.
- `multi-backend-cli-parity`: overflow from token counts (N12 §4), usage
  with cache fields (N12 §2), and the capsule exec-fn and MCP server
  (N11 §6.1–§6.3).
- `tui-phase-loader-classpath`: adds no new implementation-namespace
  entry (N1.AR.3, N1.AR.4).

## Canon questions for the operator

Recorded in the specs; none is resolved here.

1. N3 registration, which Dewey 020 says must come from an approved
   decision, not from the code:
   - the `:workflow/dag-*` events;
   - the dependency-block and override events;
   - a phase schema-violation event, named per §6.2;
   - the Annex A.3 agent and failover events;
   - a phase-completed stop-reason field;
   - N2 §4.2 and §4.3's phase-failed and machine-transition events, or
     their mapping onto phase-completed `:failure` and `workflow/failed`;
   - an owner tenant on the event envelope, which the RFC's
     owner-on-every-record row needs (N3 §7.1: an envelope change is a
     change to N3).
2. `:task/id`: a string in N1 §2.28 and N2 §3.2.1, a uuid in N3, N6,
   N11 and N5-delta-3. Dependency key: `:task/deps` in N2 §13.4,
   `:task/dependencies` in N6 and N5-delta-3.
3. N4 §2.3 and N13 §4.1 give `:rule/applies-to` different shapes.
4. OPSV: no effect class for permanent apply (N10 §1.5). N6 §2.8's
   rollback status has no unresolved value, which N7 §7.3 requires.
5. Ariadne §11.1's tenant-less agent principal against the shipped
   schema, which requires `:principal/tenant-id`. Retiring
   `[:tenancy :require-operator?]` is a behavior change. Whether an
   engagement is two-party, given the RFC's repo and fleet re-target, is
   open.
6. N5: `mf run` and `mf doctor` sit outside §2.1's structure.
   §8.4.2 has no code for a missing prerequisite tool.
7. N11 §6.4 defines governance hooks only for Claude.
   Agent-CLI agnosticism has no normative home.
8. Whether the phase loader's config-driven requires of other components'
   implementation namespaces breach N1.AR.4.
9. Dewey 021's `:blocked-by` against the proposed `:spec/depends-on`.
10. N1 §2.33 requires a stable `:spec/id` UUID; 76 of 80 work specs lack
    one.
11. Stale canonical text:
    - `I-DOGFOOD-RESILIENCE` says N3 §3.17 and a 90 s watchdog;
    - N4 §14 still cites N4-delta;
    - `t3-delta.svg` row 2 predates the miniforge-control v2 consume.

## Testing Plan

No code changes. Checks run:

- Every in-repo `:theme/normative-refs` `:doc` path resolves, and each
  cited section heading exists.
- Every clause cited in a changed line was read in the current canon.
- `work/themes.edn` and every `work/*.spec.edn` parse as EDN;
  `bb work:queue` regenerates the queue.
- `bb pre-commit` on each commit; `bb pr-budget`.

## Deployment Plan

None.

## Related Issues/PRs

- miniforge-ai/miniforge#975: moved the standards submodule.
- miniforge-ai/miniforge#1751 (2bf49127d): reclassified N4-delta.
- miniforge-ai/miniforge#2684: trimmed landed work from the blocker and
  high specs.

## Checklist

- [x] Every changed ref resolves, and its section exists
- [x] Each correction cites the canonical clause it follows
- [x] Canon gaps recorded as questions, not resolved
- [x] Mac-loop specs and canonical documents untouched
- [x] Adversarial review and rules review
