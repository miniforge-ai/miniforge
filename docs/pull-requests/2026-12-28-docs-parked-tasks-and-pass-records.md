<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(design): parked tasks and pass records, a proposal for review

## Overview

One design note, `docs/design/parked-tasks-and-pass-records.md`, in two parts.

1. Part 1 lets the implementer ask to park a task that cannot pass its gates as
   specified. A planning pass answers. Nothing is let through.
2. Part 2 asks whether a role should read a record of its own earlier passes, and how to
   test that.

The operator asked to review this design. The session that opened the PR does not merge
it.

## Motivation

Dogfood run `5f5ea923` (2026-12-28) spent its redirects on findings the implementer
could not clear by rewriting.

1. Its first pass moved an old `catch` block into a new function, and the policy gate
   judged the block as new code. Its second pass did not know why the block had moved.
2. The policy judge refused an accessor that the spec asks for by name. The reviewer
   later asked for that accessor back.

On a repair pass the implementer can only change code. With the Codex backend each pass
is also a new session, which gets no account of what the earlier pass changed or why.

## Changes in Detail

1. `docs/design/parked-tasks-and-pass-records.md`, new, in two commits.
   1. **The problem** and **What exists**: the run, the retry prompt's sections, what a
      checkpoint keeps of them, what the gates and N4 allow.
   2. **Part 1, parking a task that cannot pass.** A park request names a finding, a
      ground and a proposed spec. A planning pass answers "fix it in the task" or "park".
      A parked run stops without failing, and its spec waits on the proposed one. The
      part lists eight limits and two cheaper changes to make first.
   3. **Part 2, pass records.** What a record would hold, why it is not an instruction,
      and where that rule is weak. Seven conditions to compare, in N15's terms, and
      eight ways the idea may be wrong.
   4. **What review changed.** Five changes an adversarial review of the first draft
      forced, and one point left open.

No code changes, and no work spec.

### Decisions

1. Part 1 lets no finding through. The first draft did, and N4 §6.3.1 forbids it for a
   blocking finding.
2. Neither part has a work spec. Part 1 needs normative text first. Part 2 needs the
   comparison first.
3. Part 2 does not use `components/deliberation-workspace`. N14 §0.5 keeps repository
   data out of its experimental profile.

## Testing Plan

1. Each statement about the code or a spec was checked against the source it names.
2. An independent adversarial review read the first draft against the code and the
   specs. Each of its claims that the note relies on was then checked in the source.
3. The account of run `5f5ea923` was checked against the run's log and its recorded gate
   events.
4. `plainspeak` and `markdownlint` pass on both documents.
5. `bb pre-commit` passed on each commit.

## Deployment Plan

No deployment steps. Only documents.

## Related Issues/PRs

1. [#3609](https://github.com/miniforge-ai/miniforge/pull/3609) adds the work spec for
   keeping a run's gate denial history across a resume. The design work turned it up.
2. [#3503](https://github.com/miniforge-ai/miniforge/pull/3503) is the design for strict
   mode and the hygiene loop, which this note follows in form.
3. [miniforge-standards#167](https://github.com/miniforge-ai/miniforge-standards/pull/167)
   fixed the rule text that run `25565635` lacked.
4. `work/meta-agent-repair-loop-intervention.spec.edn` is the queued work nearest to
   Part 2.
5. `specs/normative/N4-policy-packs.md` §6.3.1,
   `specs/normative/N14-shared-deliberation-workspace.md` and
   `specs/normative/N15-collective-cognition-harness.md`.

## Checklist

1. [x] Each claim about the code names the function or file that shows it.
2. [x] The note says what is not decided and where it may be wrong.
3. [ ] The operator has reviewed the design.
