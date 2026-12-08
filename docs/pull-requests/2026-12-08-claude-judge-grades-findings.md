<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): the judge grades its findings, and a minor one does not block

## Overview

The policy gate's LLM judge now grades each finding `:critical`, `:major`
or `:minor`:

- `:critical`: the code is wrong or unsafe because of it.
- `:major`: a clear breach of the rule that a reviewer would hold the
  change for.
- `:minor`: worth noting, not worth holding the change for.

A finding the judge grades `:minor` is recorded as a warning and does not
block, whatever its rule's enforcement. Findings graded `:critical` or
`:major`, and findings with no grade or one off the scale, keep their
rule's enforcement, so a judge that does not grade still blocks as before.
The demotion applies only to the judge: deterministic rules (content
scans, capabilities) are unchanged, and the minor findings stay in the
gate result's warnings for the loops that read it.

## Motivation

Finding 52, the policy-verify drip-feed: a task's tests pass, and each
verify round the judge denies findings the previous round did not report,
until the task runs out of redirects. In run 20
(`n08-otel-trace-context`, base 9da0524) tests passed in all six verify
rounds, and policy-verify denied each one:

- R1: a literal in `hex.clj`, a hand-built span-context map in
  `span.clj`, a comment in `hex.clj`.
- R2 and R3: a regex literal used twice in a test, a section comment in a
  test, a test's version strings `"01"` and `"ff"`, a comment in `hex.clj`,
  two validation-boundaries findings. None repeated an earlier round's.
- R4 to R6: one test's malformed inputs. R4 asked for named constants for
  `"aaaa"`, `"1"` and `"011"`; the agent extracted them. R5 asked the same
  for `"zz"`, and R6 for the `\z` the agent built `"zz"` from.

The task failed with "Exceeded 5 redirects". Policy-verify findings that
changed every round also ended tasks at the redirect cap in runs 16, 26,
32, 33, 40, 41, 43 and 45. The operator's call: have
the judge grade its findings, and never block on a minor one; other
policies, and the meta loops, can still act on it.

The alternative considered was blocking on only the most severe share of a
round's findings, a percentile cut. That ties whether a finding blocks to
how many other findings the judge reports in the same round, which is the
instability this addresses. A grade is a property of the finding alone.

## Changes in Detail

1. `components/semantic-analyzer/resources/semantic_analyzer/judge-prompt.edn`:
   both system prompts ask for a `:grade` in each violation map and define
   the three grades.
2. `components/semantic-analyzer/src/ai/miniforge/semantic_analyzer/parsing.clj`:
   new `grades`. `raw->violation` keeps the judge's grade under
   `:semantic/grade` when it is one of `grades`, given as the keyword or
   its name; otherwise the violation has no grade. It reads the grade with
   the coercion already used for `:rule-id`, renamed from `->rule-kw` to
   `->model-kw` for both (one caller, in `judge.clj`). `raw->violation`'s
   stratum moves from 0 to 1, and the two functions that call it from 1
   to 2.
3. `components/gate/src/ai/miniforge/gate/policy_pack/demotion.clj` (new):
   `demote` splits a judge entry, moving the findings a predicate holds for
   to a `:warn` copy whose message says why and names their sites
   (`site`); a finding with no line (the judge's 0) is named by its file
   alone. The findings stay in the copy, so the gate's warning gives each
   one's rationale and quote (item 8), while the entry's message, which
   rule evidence records (`checks/violation-summary`), holds no judge
   prose.
   `demote-minor` applies it to findings graded `:minor` in every judge
   entry that still acts. The judge runs only for `:hard-halt` and
   `:require-approval` rules (`rules/semantic-judge-applies?`), so no
   `:audit` finding is raised to a warning.
4. `components/gate/src/ai/miniforge/gate/policy_pack/scope.clj`:
   `scope-entry` demotes findings outside the change through `demote`,
   replacing its own copy of that split and its message helper. Its
   warnings now give each finding's rationale (item 8); its evidence is
   unchanged, and a finding with no line is never outside the change.
5. `components/gate/src/ai/miniforge/gate/policy_pack/evaluation.clj`:
   `compiled-check-result` runs `demote-minor` after change scoping. A
   minor finding outside the change is warned of once, as outside it.
6. `components/gate/resources/config/gate/messages/en-US.edn`: the
   `:policy-pack/graded-minor` warning.
7. `components/gate/src/ai/miniforge/gate/policy_pack.clj`: the namespace
   docstring describes grading.
8. `components/policy-pack/src/ai/miniforge/policy_pack/detection.clj`:
   `violation->warning` renders its message with `violation-message`, as
   `violation->error` does: an entry carrying judge findings lists each
   as `file:line — rationale [quote]`; any other entry's message is its
   own, as before. In the gate, judge findings reach a warning only by
   demotion, as `rules/semantic-judge-applies?` runs the judge only for
   acting rules. Through `policy-pack.core/check-artifact`, which judges a
   `:custom` rule whatever its action, a `:warn` or `:audit` judge rule's
   warning now lists its findings too. This changes the output of a
   `policy-pack` interface function; its callers are the gate's
   `compiled-check-result` and `policy-pack.core`.

## Testing Plan

1. `parsing-test`: a grade given as `:minor`, `"minor"`, `":minor"` or
   with surrounding whitespace is kept; none, `"trivial"`, `:std/minor`
   and `3` give no grade. `prompts-test`: both prompts ask for and define
   the grade. With main's `parsing.clj` and prompt, these fail 8
   assertions.
2. `policy-pack-scope-test`, through the verify gate: a minor finding
   inside the edit passes with a "Graded minor" warning; beside a major
   one, only the major one blocks and the warning names only the minor
   one; a minor finding outside the edit is one warning, as outside the
   change. The warning gives the judge's rationale, for a minor finding
   and for one outside the change; a minor finding at line 0 is named by
   its file. With an event stream, the `:gate/rule-applied` evidence of a
   rule whose finding is demoted names its site but holds neither the
   judge's rationale nor its quote, which the returned warning gives. The
   existing tests keep an ungraded finding inside the edit blocking. With
   main's `evaluation.clj`, the new test fails 3 assertions and errors on
   4. With main's `violation->warning`, 3 assertions fail here and 1 in
   `detection-test`; with the rationale in the entry's message, 2
   assertions fail, the evidence test's among them; printing line 0 as `:0` fails 1.
3. Every gate, semantic-analyzer and policy-pack test namespace: 628
   tests, 4000 assertions, 0 failures.
4. `clj-kondo --lint` on the changed Clojure files: 0 errors, 0 warnings.
   Stratum lint passes.

## Deployment Plan

No migration. The judge's answers gain a `:grade` key; the parser reads
answers without one, which keep blocking. A rule's own enforcement still
applies to every finding the judge grades `:critical` or `:major`.

## Related Issues/PRs

Finding 52 (dogfood runs 16 to 45). The meta loops' handling of minor
findings is unchanged by this PR.

Base branch: `main`. Depends on: none.

## Checklist

- [x] Regression tests fail on the previous code
- [x] An ungraded or unparseable judgement still blocks
- [x] Adversarial review and pinned-standards check
