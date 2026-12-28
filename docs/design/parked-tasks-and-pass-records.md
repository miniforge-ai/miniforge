<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Parked tasks and pass records

Status: a proposal for review. Nothing here is built, and neither part has a work spec.
An adversarial review of the first draft changed both parts. The last section says how.

## The problem

A gate or the reviewer blocks, and the workflow hands the phase back to the implementer.
Two things are then missing.

1. **No legal move for a task that cannot pass.** On a repair pass the implementer can
   only change code: `:already-implemented` is refused there. It cannot say "this task, as
   specified, cannot clear this finding". It rewrites until the redirects run out.
2. **No account of its own earlier passes.** With the Codex backend each pass is a new
   session. It gets the files, the latest findings and the gate denials of earlier rounds.
   It does not get what an earlier pass changed or chose, or why.

Dogfood run `5f5ea923` (2026-12-28) shows both. Its spec is
`work/observe-own-prs.spec.edn`. It failed verify three times on the policy gate, with
lint and tests green. It passed on the fourth pass and then failed review.

1. Pass 1 flattened `enter-observe`. That moved an old `(catch Throwable t` block into a
   new function. The gate judges a form the task base cannot vouch for as new code, so an
   old violation became this task's.
2. Pass 2 did not know why the block had moved. It rewrote the exception handling. The
   judge then suggested that the monitor return anomalies itself. That is a change in
   `pr-lifecycle`, which the spec forbids.
3. From the first verify on, the judge refused the accessor
   `(or (:pr/number info) (:pr-number info) (:pr/id info))` as validation in the interior.
   The spec asks for those three key shapes by name. Three passes reshaped the code until
   the judge let it through.
4. The reviewer blocked the reshaped code and asked for that accessor back, character for
   character. Two more of its blocking issues were on the exception handling that pass 2
   wrote to answer the judge.

Undoing pass 1's extraction would have cleared the first finding. No later pass could
know that. The accessor could not be cleared at all: one gate refuses it and the other
requires it.

## What exists

### In the repair loop

1. The worktree is kept between passes. Each phase boundary commits it, so the change of
   each pass is a commit.
2. A retry prompt has these sections. `implement_context.clj` gathers them and
   `agent/implementer/prompt.clj` renders them.

   | Section | Holds | From |
   |---|---|---|
   | Gate denial | the latest denial: message, file, line, quoted code | the latest phase result |
   | Earlier gate denials | what earlier rounds were denied for | `:execution/gate-failure-history` |
   | Test failures | the failing tests and their output | verify's latest result |
   | Review feedback | the reviewer's issues | review's latest result |

   The second section ends "do not reintroduce any of them".
3. `:execution/gate-failure-history` is not one of `persisted-execution-keys`, so
   `mf resume` loses it. Its work spec is in
   [#3609](https://github.com/miniforge-ai/miniforge/pull/3609).
4. Each review rejection appends a typed repair request, with its findings, to
   `:execution/phase-handoffs` (`phase-handoff/repair-request`). The checkpoint keeps that
   list. The implementer is shown the latest one only.
5. `[:execution/phase-results :implement]` is replaced on each pass. It holds the pass's
   summary and the paths of the changed files. No later pass is shown the summary.
6. The reviewer is shown the gates' warnings. It is not shown what the gates denied in
   earlier rounds.
7. `agent/implementer/session.clj` passes a saved session id as `:resume`. Only
   `claude-args` turns it into `--resume`. So a retry carries its whole transcript with
   the Claude backend and nothing with Codex. `work/multi-backend-cli-parity.spec.edn`
   covers resume for Codex.
8. `work/meta-agent-repair-loop-intervention.spec.edn` is queued and not built. In it a
   supervisor notices a loop, reads the recent reviews and writes an instruction for the
   implementer. `agent/meta_protocol.clj` has the `:intervention/addendum` it would use.

### At the gates

1. The policy gate demotes a finding to a warning when it lies outside the change or was
   there before it (`gate/policy_pack/scope.clj`). That is part of judging the change. The
   implementer has no say in it.
2. The policy judge gets the rules and the changed files (`gate/policy_pack/judge.clj`).
   It does not see the spec. A repository can tighten the gate and never loosen it, and a
   task cannot change its own check (`docs/design/strict-mode-and-hygiene-loop.md`).
3. A rule whose findings block has severity `:high` (N13-delta §7.6). N4 §2.3.1 says such
   a finding MUST block. N4 §6.3.1 says it MUST NOT be overridden: bypassing it is an
   authorization decision (N8 §3). A waiver does not change the gate's result.
4. A policy finding has no id. It is a rule, a file, a line and the quoted code.
5. The curator lists changed files outside the spec's scope (`detect-scope-deviations`).
   The reviewer's `implementation-handoff-gate` fails on any.
6. `:needs-decomposition` ends the run. Its message says a meta-agent can split the task.
   Nothing acts on it.
7. A workflow has five redirects (`:max-redirects`). Then it fails.
8. N5-delta §7.1 lists `request-replan` and `waive` as interventions.
   `operator/application.clj` marks both not applied.
9. Old findings are the hygiene loop's work: `mf hygiene` scans, and starts a run to fix
   them. It is designed and not built.

## Part 1: parking a task that cannot pass

### The move

The implementer may answer a blocking finding with a **park request**. It says that the
task, as specified, cannot clear the finding. It names the finding by what the gate
wrote: the rule, the file and the quoted code. It gives a ground, a reason of a sentence
or two, and a proposed spec. It still fixes everything it can.

| Ground | The implementer says | In run `5f5ea923` |
|---|---|---|
| `:outside-scope` | the fix is in files the task may not change | "have the monitor return anomalies": `pr-lifecycle` |
| `:spec-conflict` | the spec asks for what a gate refuses, or two gates ask for opposite things | the accessor |

Old code is not a ground. The gate already sets aside what the change left alone. Code
the change moved is cleared by undoing the move. The rest belongs to the hygiene loop.

A park request lets no finding through. No gate result changes, and nothing is released.
That is the difference from a waiver, and it is why N4 §6.3.1 does not stand in its way.

### Who agrees

The request is a request for a replan. N5-delta §7.1 has that intervention, and N2 §3.1.2
allows re-planning mid-run only as an explicit transition or intervention.

It goes to a planning pass, since the planner owns what the task is. The planner gets
the spec, the finding as the gate wrote it, and the request. It gives one of two answers.

1. **Fix it in the task**, and how. The request is refused. The answer goes back to the
   implementer with the finding. That finding cannot be parked again.
2. **Park.** The run stops in a state of its own, not as failed. The spec returns to
   `work/` with the proposed spec in its `:blocked-by`. The CLI writes the proposed spec
   to `work/proposed/` in the launching checkout, where it already moves specs
   (`spec_kanban.clj`). The task's worktree and branch are kept.

With an operator attached, the same request can go to the decision queue
(`control-plane/decision_queue.clj`) in place of the planner.

A model may decide this because parking lets nothing through. A wrong "park" costs a
stalled spec and a proposed spec to throw away. A wrong "fix it" costs what the loop costs
today.

In run `5f5ea923` the accessor finding came in the first verify. A park request then
would have ended the run after one verify, with a proposed spec to normalize PR infos
where they enter. That is the fix the judge asked for.

### Limits and open points

1. **Weak checks.** Before the planner is asked, the run can check three things. The
   finding is in the latest denial. A named file is outside the scope. A named spec item
   exists. That keeps out nonsense only. The planner's answer carries the weight.
2. **The same finding.** "Cannot be parked again" needs a way to match a finding across
   passes. Lines shift and the judge rewords. `repair-loop/review-fingerprint-fuzzy`
   exists because exact matching fails for review issues.
3. **DAG tasks.** A task's sub-workflow gets its description, criteria and files in scope
   (`dag-sub-workflow/task-sub-input`). It does not get the spec's constraints. Parking
   one task of a DAG is a replan of the DAG, and that is not designed here.
4. **Accepting a proposed spec.** A spec in `work/proposed/` is not in the queue:
   `bb work:queue` reads the top level of `work/` only. A person accepts it by moving it.
   An accepted spec's constraints bind later runs, so this step is not for an agent.
5. **The proposed spec's place.** It is not written in the task's worktree. A file there
   outside the scope trips `detect-scope-deviations`.
6. **Review convergence.** A refused request leaves the review fingerprint as it was, and
   `compute-stagnated?` may then end the run. The two need one rule.
7. **Shipping with a known finding** is a waiver: N4 §6.3.1, N5-delta `waive`, N8 §3.
   This design does not propose it.
8. **Normative text first.** The parked state and a replan requested by an agent need a
   statement in N2 or N5-delta before code.

### Cheaper changes first

Two changes need no new mechanism, and each would have changed run `5f5ea923`.

1. **A finding on code the base file holds says so.** The gate has the base text
   (`git-change/base-text`) and can place the quote in it (`placement/quote-spans`). The
   finding still blocks. Its message adds that the code was in the base and that the form
   holding it was edited. Pass 2 lacked exactly that.
2. **The reviewer is shown the earlier denials.** It would then know that the policy gate
   had refused the accessor, and would not ask for it back.

### Order of work

1. The two cheaper changes, each as a work spec.
2. Normative text for the park request.
3. The request alone, recorded and not acted on. It shows how often agents ask, and on
   which ground.
4. The planner's answer and the parked state.
