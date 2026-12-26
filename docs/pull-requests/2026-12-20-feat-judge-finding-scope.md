<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): choose how far a change reaches for policy judge findings

## Overview

The policy gate blocks on an LLM judge finding only inside the forms a change edits. Since #3243, a finding there
whose quoted code sits only on lines the change left alone is a warning too. That narrowing is now a governance
setting, `[:governance :policy-judge :policy-judge/finding-scope]`. Its default, `:edited-lines`, keeps it;
`:edited-forms` turns it off, so every finding inside an edited form blocks.

## Motivation

Dogfood run 6 (2026-12-14) failed on its redirect limit. Round 2 blocked a `"main"` literal from April in a
function the run had edited, and each fix that followed drew new findings. The operator asked for the narrower
scope as a setting, defaulting to the lines a change wrote. #3243, #3248 and #3256 then put a narrower rule on
main: a finding counts against a change only when the change made the code worse than the base. This PR keeps
that rule as the default and lets an operator choose whole edited forms instead.

## Changes in Detail

1. `config`: a new governance file, `config/governance/policy-judge.edn`, with `{:policy-judge/finding-scope :edited-lines}`.
   It loads like the other governance files: shipped default, profile, then `[:governance :policy-judge]` in the
   user's config. Its digest is in `digests.edn`. `mf config set governance.policy-judge.policy-judge/finding-scope
   edited-forms` stores the keyword, and `mf config validate` reports a value that is not a keyword.
2. `gate`: `policy-pack.finding-scope` checks the setting against a Malli schema.
   1. `:edited-lines` keeps `scope/pre-existing?`: a finding inside an edited form is a warning when its quoted
      code sits only on lines the change left alone.
   2. `:edited-forms` skips that step. A finding outside the edited forms is still a warning.
   3. Any other value is an `:invalid-input` anomaly. `policy-pack.evaluation` turns it into one blocking error,
      `:policy-pack/finding-scope-invalid`, naming the value and the setting, and judges nothing under it.
3. `gate`: `policy-pack.evaluation` reads the setting once per gate run and passes it to
   `scope/scope-violations`.
4. Spec N13-delta §2.5 item 6 describes the setting.

The first version of this PR scoped findings to the lines a change wrote, from the diff's hunks. It conflicted
with #3243's rule on main, which covers the same cases from the quoted code. Merging main dropped that code.

## Testing Plan

1. `with-edited-forms-a-finding-the-base-already-had-blocks-test`: under `:edited-forms`, a finding quoting a line
   the change left alone inside the edited form blocks, and one outside it still warns.
2. `an-unknown-finding-scope-fails-the-gate-test` sets `:edited-line`: the gate fails with one
   `:policy-pack/finding-scope-invalid` error naming the value, even for a finding outside the edit.
3. The other scope tests run with `:edited-lines`, whatever the host's config says, so they cover the default.
4. `load-governance-config-policy-judge-test` and the digest test check the shipped default and its digest,
   with the host's own overrides stubbed out. `config-set-stores-typed-values-test` checks that `mf config set`
   stores the setting as a keyword.
5. Making the setting always demote, never demote, accept any value, or not fail the gate on an unknown value
   each fails at least one test.

## Deployment Plan

Ships with the next release. The default keeps main's behaviour, so nothing changes unless an operator sets
`:edited-forms`. A value the gate does not know fails every policy gate run until it is fixed.

## Related Issues/PRs

1. #3243, #3248 and #3256 (merged): the rule this setting switches.
2. #3057: the judge keeps its verdicts for a run. Dogfood run 7 waits for both.

## Checklist

1. [x] The default keeps main's behaviour.
2. [x] An unknown value fails the gate and names the setting.
3. [x] The shipped config's digest matches it.
