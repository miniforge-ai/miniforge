<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): implementer prompt defers to its policy rules

## Overview

The implementer's system prompt told the agent to "Use ex-info with
descriptive messages and data maps" and to "Add comprehensive docstrings and
comments". The same system prompt ends with the `## Policy Rules — Required
Behaviors` section, whose exceptions-as-data entry says to reach for
`(anomaly/anomaly ...)`, not `(throw (ex-info ...))`. Policy-verify then denies
code that follows the generic guideline.

The implementer prompt now has a Standards Enforcement section: each appended
policy-rule entry is a constraint the code must honor, and it wins over the
generic Guidelines. The two conflicting guidelines no longer prescribe
ex-info or comprehensive comments. The reviewer prompt drops its two ex-info
lines for the same reason.

## Motivation

Linux dogfood loop, run 9 of `configurable-spec-types` on 9811e25. Verify
round 2 denied `(throw (ex-info "spec-intent-types.edn failed
AllowedSpecIntentTypes validation at load time" ...))` under
exceptions-as-data and localization, spending one of the run's redirects.
Run 6 of `phase-transition-graph-validator` cycled between throw-at-load and
fail-fast designs across verify rounds.

`build-implement-task` builds the implementer's `:task/behavior-addendum` with
`phase/load-guidance-addendum`, which appends behaviors from the bootstrap
seed rules (exceptions-as-data and localization among them) after the
implementer's own text. The planner, reviewer and releaser prompts each have
a "Standards enforcement" section telling the agent how to treat that
appended section; the implementer prompt had none, and its Guidelines gave
the opposite instruction.

The reviewer prompt listed "Appropriate use of ex-info with data maps" as a
review criterion and "Comprehensive error messages with ex-info" as an
example strength, while its own appended rules include exceptions-as-data.

## Changes in Detail

- `components/agent/resources/prompts/implementer.edn` (version 1.2.2):
  - New `## Standards Enforcement` section after Guidelines: the runtime may
    append the policy-rule section; verify and review check the code against
    the project's rules; where an entry and the Guidelines disagree, the
    entry wins.
  - Guideline 1: "Docstrings state the contract; comments explain why, not
    what" replaces "Add comprehensive docstrings and comments where
    appropriate".
  - Guideline 7: report failures in the project's established form and
    follow the Policy Rules section when it covers error handling, in place
    of "Use ex-info with descriptive messages and data maps".
- `components/agent/resources/prompts/reviewer.edn` (version 1.3.1):
  - Criterion 3: failures reported the way the project's policy rules
    require, in place of "Appropriate use of ex-info with data maps".
  - Output Format example: the second example strength no longer praises
    ex-info.

Not changed, left for an operator decision:

- self-documenting-code (009) is not in `bootstrap-seed-rule-order`, so the
  implementer is not told what policy-verify checks about comments. The seed
  is a curated list (N13 Appendix A).
- The reviewer's "Present-nil map access" bullet recommends
  `(or (:k m) default)`, which clojure 210's map-access section marks BAD. In
  run 8 the reviewer blocked on a `get`-with-default line and proposed that
  form.

## Testing Plan

- New `test-prompts-defer-error-handling-to-the-policy-rules` in
  `prompts_test.clj`:
  - no text in the implementer or reviewer prompt data names `ex-info`;
  - the implementer system prompt names the `## Policy Rules — Required
    Behaviors` heading and says an entry wins over the Guidelines.
- Mutation: the prompts on main fail all four assertions.
- `prompts-test`, `implementer-test`, `reviewer-test`: pass.

## Deployment Plan

Merge to main. Prompt text only; no configuration or data changes. Each
process reads the two prompts once (`delay` in `implementer/prompt.clj` and
`reviewer/prompts.clj`), so a process already running keeps the old text. The
change takes effect in a process started from a checkout that includes it,
such as the next `bb dogfood` run from main.

## Related Issues/PRs

- #2612: the previous implementer prompt fix from the same dogfood loop.
- #2639: the implementer sees earlier rounds' gate denials.

## Checklist

- [x] Implementer prompt ranks appended policy rules above its Guidelines
- [x] No ex-info prescription in the implementer or reviewer prompt
- [x] Test fails on the previous prompt text
