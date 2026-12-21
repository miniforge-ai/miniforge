<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): choose how far a change reaches for policy judge findings

## Overview

The policy gate blocks on an LLM judge finding only where a change reaches. That reach is now a governance
setting, `[:governance :policy-judge :policy-judge/finding-scope]`, and its default narrows from whole
top-level forms to the lines the change wrote.

## Motivation

Dogfood run 6 (2026-12-14) failed on its redirect limit. Its tests passed from the second verify round on.
Its first redirect was a failing test. The other four trace back to one finding on an old line: round 2 blocked
a `"main"` literal from April in a function the run had edited. Each fix that followed (a constant, a config
key, a config accessor) drew new findings. The last round blocked on old un-namespaced keys in a config file
the run had touched only for that fix: an EDN file is one form, so one edited line put the whole file in scope.
Under `:edited-lines`, the round 2 finding would have been a warning.

## Changes in Detail

1. `config`: a new governance file, `config/governance/policy-judge.edn`, with `{:policy-judge/finding-scope :edited-lines}`.
   It loads like the other governance files: shipped default, profile, then `[:governance :policy-judge]` in the
   user's config. Its digest is in `digests.edn`. `mf config set governance.policy-judge.policy-judge/finding-scope
   edited-forms` stores the keyword, and `mf config validate` reports a value that is not a keyword.
2. `gate`: a new namespace, `gate.written-lines`, returns the lines a change wrote, and every line of each form the
   change edited without writing a line in it, such as one it only deleted lines from. A line such a form shares
   with a form the change wrote in still counts.
   1. A form in which the change removed more lines than it wrote back counts whole, even when the change also
      wrote a line in it. Otherwise deleting a guard and writing one line elsewhere in its function would narrow
      a finding about the missing guard to that one line, where deleting the guard alone would not.
   2. `git-change/cuts` reads those places from the hunk headers of the zero-context diff. A pure deletion counts
      only when one form of the base held both its last line and the line after it. Removing a form's metadata
      line then cuts that form, and removing a whole form cuts neither neighbour.
3. `gate`: `policy-pack.finding-scope` checks the setting against a Malli schema and picks the scope.
   1. `:edited-lines` scopes findings by `written-lines/written-lines`. A finding elsewhere is a warning that
      says "Outside the lines this change wrote".
   2. `:edited-forms` scopes them by `edited-lines`, as before.
   3. Any other value is an `:invalid-input` anomaly. `policy-pack.evaluation` turns it into one blocking error,
      `:policy-pack/finding-scope-invalid`, naming the value and the setting, and judges nothing under it.
4. `gate`: `policy-pack.evaluation` reads the setting once per gate run and passes the scope to
   `policy-pack.scope`.
5. Spec N13-delta §2.5 item 6 describes the setting.

To keep the old behaviour, set `{:governance {:policy-judge {:policy-judge/finding-scope :edited-forms}}}` in
`~/.miniforge/config.edn`.

Rejected: keeping whole forms and asking the judge to report an old literal under one rule. It would still
block a change on code it did not write, and only the judge prompt would hold the policy.

## Testing Plan

1. `written-lines-are-the-lines-a-change-wrote-test` covers a line written inside a form, a form only deleted
   from, both in one change, a form cut from and written in, a form removed from between two others, a line
   shared by a written form and an edited one (EDN and Clojure), EDN data, a file not read as forms and
   unreadable content, plus a form rewritten shorter and a form whose metadata line was removed.
   `cuts-mark-where-a-diff-removes-more-than-it-writes-test` covers a pure deletion, a net deletion, an addition
   and a one-for-one change.
2. `with-edited-lines-a-finding-blocks-on-a-line-the-change-wrote-test` runs the gate against a git checkout: a
   finding on the written line blocks and one elsewhere in its form warns, a form only deleted from blocks
   anywhere in it, so does a form cut from and written in or stripped of its metadata line and written in, and
   a new file blocks on every line.
3. `an-unknown-finding-scope-fails-the-gate-test` sets `:edited-line`: the gate fails with one
   `:policy-pack/finding-scope-invalid` error naming the value, even for a finding outside the edit.
4. The existing scope tests run with `:edited-forms`, so they keep covering the old reading.
5. `load-governance-config-policy-judge-test` and the digest test check the shipped default and its digest,
   with the host's own overrides stubbed out. `config-set-stores-typed-values-test` checks that `mf config set`
   stores the setting as a keyword.
6. Undoing each part on its own fails at least one test: the reading, the deletion-only forms, the cut forms
   (ignoring cuts, dropping pure deletions or rewrites, skipping or loosening the base check, or misplacing a
   cut's line or base lines), the refusal of an unknown value, the message, and the narrowing inside written
   forms.
