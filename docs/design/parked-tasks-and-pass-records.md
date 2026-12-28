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
lint and tests green. It passed on the fourth pass, failed review, and ended at five
redirects after 99.8 minutes and at least 4.0 million tokens.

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
5. Pass 5 put the accessor back. The judge refused it again, and it was the only finding
   left.

Undoing pass 1's extraction would have cleared the first finding. No later pass could
know that.

Inside the task's three files the accessor could not be cleared: one gate refuses it and
the other requires it. The same expression is already in `pr-info->worklist-entry`, a
private function in `observe_phase/worklist.clj`. That file is outside the spec's scope,
and no gate pointed to it.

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
   It does not see the spec. The strict-mode design holds that a task cannot change its
   own check (`docs/design/strict-mode-and-hygiene-loop.md`).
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
or two, and a proposal: a new spec, or a change to the task's own. It still fixes
everything it can.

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
   `work/`. The CLI writes the proposal to `work/proposed/` in the launching checkout,
   where it already moves specs (`spec_kanban.clj`). A proposed new spec goes in the
   parked spec's `:blocked-by`. The task's worktree and branch are kept.

With an operator attached, the same request can go to the decision queue
(`control-plane/decision_queue.clj`) in place of the planner.

A model may decide this because parking lets nothing through. A wrong "park" costs a
stalled spec and a proposed spec to throw away. A wrong "fix it" costs what the loop costs
today.

In run `5f5ea923` the accessor finding came in the first verify. A park request then
would have ended the run after one verify. Its proposal could be either of two. One
widens the task's scope by `worklist.clj`, so that it reads numbers through the function
that file has. The other is a new spec to normalize PR infos where they enter, which is
the fix the judge asked for.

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

## Part 2: pass records

### The idea

A pass is one agent session in one phase of one task. Each pass leaves a **pass record**,
and the next pass of the same role on the same task reads the records before it.

N14 writes this for a team of agents at one time. Here the team is one agent across time.
A later pass is a different session, and it shares nothing with the earlier one but the
files.

N14 §5.1 already makes each activation a new session with no private memory. What
persists has to be on the board. A pass record follows that rule. Session resume does
not: a resumed transcript is private memory.

N14 and N15 are written for the team. A workspace belongs to one run, and its
experimental profile takes no repository data yet (N14 §0.5). N15's candidate conditions
are the team's. Its controls stand for any claim (N15 §0.4), and the comparison below
uses them.

### What a record would hold

| Part | Written by | Holds | Today |
|---|---|---|---|
| what the gates said | the runtime | the denials and review findings of each round | kept; earlier review findings are not shown |
| what the pass did | the runtime | its commit, its summary, the findings it cleared and the ones it drew | the commits and the latest summary; none shown |
| what the agent says | the agent | decisions with the reason and what was rejected; assumptions | no |

The agent's part is text only: a few hundred characters an entry, with no code, diffs or
transcripts (as N14 §2.2).

### A record is not an instruction

This is the rule the idea stands on. A record says what an earlier pass did and thought.
It does not permit anything.

1. No code reads a record as configuration. It feeds the prompt and nothing else. It
   cannot change the task, its scope, its constraints, a gate or a tool permission.
2. The prompt shows each entry with its pass number. The task and the current findings
   come first.
3. A later pass may reverse an earlier decision. The prompt says so.
4. Only the same role on the same task in the same run reads them. The reviewer and the
   judge do not: an implementer's reasons would be advocacy there.
5. The runtime writes the identity fields. The agent cannot set them (as N14 §0.5).

Items 1, 4 and 5 and the order in item 2 can be held by code and tested. Item 3 is
wording in a prompt.

Three things weaken the rule, and the review found two of them.

1. **A label cannot say what to keep.** A retry reads only passes that failed. "Pass 2,
   verify failed" marks every entry alike. What the runtime can say for each finding is
   which pass cleared it and which pass drew it.
2. **The prompt already holds an instruction from history.** The earlier denials end "do
   not reintroduce any of them". In run `5f5ea923` the reviewer then asked for denied code
   back, and the fifth pass was handed both.
3. **A record can persuade.** The runtime can keep a record from changing what the agent
   is allowed to do. It cannot keep a record from changing what the agent chooses to do.

So every effect has to stay behind a gate. With Part 1 the one effect an agent's entry
can reach is a park request, and a park request passes nothing.

### How to test it

N15 asks a new claim for the two compute controls and an ablation pair (§0.4, §3). It
asks for allowances matched by cost, two tiers and replicates (§4, §5). Thresholds are
fixed before the runs (§8.3). All conditions run on one backend.

| Condition | Role in N15's terms | A retry gets |
|---|---|---|
| P0 | the incumbent | a new session; files, latest findings, earlier denials |
| P1 | C1, one continuous session | the resumed session with its whole transcript |
| P2 | C2, best of N | no retry: N new attempts from the task base, and the gates pick |
| P3 | a cheap rival | as P0, with the last pass's summary and the commits of the earlier passes |
| P4 | candidate, the runtime's part | as P3, with the findings each pass cleared and drew, and earlier review findings |
| P5 | candidate, the whole record | as P4, with the agent's entries |
| P5a | the ablation of P5 | as P5, with the agent's entries written and not shown |

P1 is the cheap rival to the whole idea. Its context grows with every pass, nobody can
read it, and it carries forward the reasoning that led to the failure.

P2 asks whether repair earns its cost at all. If N new attempts pass as often for the
same allowance, the answer to a blocked pass is another sample.

P5a separates the record from the act of writing it. An agent that must state its reasons
may work differently whether or not anyone reads them.

Success is judged once, after the run, by a check the run does not see (N15 §3). The
judge inside the loop gave different findings in each cycle of run `5f5ea923`, so its
pass is not the measure.

Measures, for each task and tier:

1. Success, and the cost to reach it.
2. Repeat findings: a later pass draws a finding under a rule an earlier pass was cited
   for.
3. Reversals: a later pass undoes an earlier one's change. Good when the change drew the
   finding; waste otherwise.
4. The share of the cost spent writing and reading records (N15 §4).

Tasks are chosen before the runs. The two runs behind this note were picked because they
failed, and a failed run often does better on a second try with no help. They can shape a
task. They are not evidence.

N15 §6.1 asks for tasks too long for one context. That is where a transcript stops
fitting and a record could earn its place. A comparison on small repair loops is a
development comparison (N15 §0.5). It can end the idea cheaply. It cannot establish it.

### Where it may be wrong

1. **Each failure seen so far has a cheaper fix.** Run `25565635` (2026-12-28) failed
   review three times on rule clauses the implementer was never sent. That was fixed in
   the standards (miniforge-standards#167). For run `5f5ea923`, see the cheaper
   changes in Part 1. Two runs make no case for a general mechanism.
2. **Resume already does it.** Then P1 wins, and the answer is resume for every backend.
3. **Sampling does it.** Then P2 wins, and the repair loop is the thing to question.
4. **The cheap rival does it.** Then P3 wins, and two prompt sections are the whole fix.
5. **The agent's account is not reliable.** A model's stated reason can be made up after
   the fact. If P4 matches P5, keep only the runtime's part.
6. **It anchors.** Run `5f5ea923` needed a reversal, and a record of "why I did this" may
   argue against one. The reversal measure shows whether it does.
7. **It carries poison.** Text the agent read in a file can reach a later prompt through
   an entry. Bounds and typing narrow this. Nothing in the comparison measures it.
8. **A supervisor's note may do better.** The queued meta-agent spec has an outside agent
   read the loop and write an instruction. It sees the pattern the looping agent cannot.
   It belongs in the comparison once it is built.

### Order of work

1. A resumed run keeps its earlier denials
   ([#3609](https://github.com/miniforge-ai/miniforge/pull/3609)). This repairs what the
   prompt already does.
2. The cheaper changes of Part 1.
3. The comparison. The agent's part is built only if P5 beats P4, P3 and P1.

If it is built, it is a small mechanism of its own. Its entries take N14's shapes
(`decision`, `blocker`, `evidence`, `supersedes`). It does not use
`components/deliberation-workspace` while N14 §0.5 keeps repository data out of it.

## What review changed

An independent adversarial review read the first draft against the code and the specs.
It said of Part 1 "do not build as proposed" and of Part 2 "do not build yet".

1. The first draft let the gate that raised a finding turn it into a warning when the
   implementer asked. N4 §6.3.1 forbids that for a blocking finding. Part 1 now parks the
   task and lets nothing through.
2. It had three grounds, each with a check by code. Two checks showed little. The third
   ground, old code, is already the gate's work and the hygiene loop's. Part 1 now has
   two grounds and calls its checks weak.
3. It wrote the proposed spec into the task's worktree, where the reviewer's scope gate
   would have refused the hand-off.
4. Its account of what exists left out five things. They are the earlier-denials
   section, the kept repair requests, the unused pass summary, the addendum intervention
   and the Codex resume work.
5. Its test compared two backends, had no sampling control, and took the in-loop judge's
   pass as success.

The review also held that the runs did not show the need for Part 1. It read the draft
before run `5f5ea923` reached its reviewer. The accessor conflict is the case for
Part 1, and one case is thin.
