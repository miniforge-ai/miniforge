<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): choose how far a change reaches for policy judge findings

## Overview

The policy gate blocks on an LLM judge finding only where a change reaches. That reach is now a governance
setting, `[:governance :policy-judge :finding-scope]`, and its default narrows from whole top-level forms to the
lines the change wrote.

## Motivation

Dogfood run 6 (2026-12-14) failed on its redirect limit. Its tests passed from the second verify round on.
Its first redirect was a failing test. The other four trace back to one finding on an old line: round 2 blocked
a `"main"` literal from April in a function the run had edited. Each fix that followed (a constant, a config
key, a config accessor) drew new findings. The last round blocked on old un-namespaced keys in a config file
the run had touched only for that fix: an EDN file is one form, so one edited line put the whole file in scope.
Under `:edited-lines`, the round 2 finding would have been a warning.

## Changes in Detail

1. `config`: a new governance file, `config/governance/policy-judge.edn`, with `{:finding-scope :edited-lines}`.
   It loads like the other governance files: shipped default, profile, then `[:governance :policy-judge]` in the
   user's config, which `mf config` now accepts. Its digest is in `digests.edn`.
2. `gate`: a new namespace, `gate.written-lines`, returns the lines a change wrote, and every form the change edited
   without writing a line in it, such as one it only deleted lines from.
3. `gate`: `policy-pack.scope` reads the setting when the judge found something.
   1. `:edited-lines` scopes findings by `written-lines/written-lines`. A finding elsewhere is a warning that
      says "Outside the lines this change wrote".
   2. `:edited-forms` scopes them by `edited-lines`, as before.
   3. Any other value fails the gate with a message naming the value and the setting.
4. Spec N13-delta §2.5 item 6 describes the setting.

To keep the old behaviour, set `{:governance {:policy-judge {:finding-scope :edited-forms}}}` in
`~/.miniforge/config.edn`.

## Testing Plan

1. `written-lines-are-the-lines-a-change-wrote-test` covers a line written inside a form, a form only deleted
   from, both in one change, EDN data, a file not read as forms and unreadable content.
2. `with-edited-lines-a-finding-blocks-on-a-line-the-change-wrote-test` runs the gate against a git checkout: a
   finding on the written line blocks and one elsewhere in its form warns, a form only deleted from blocks
   anywhere in it, and a new file blocks on every line.
3. `an-unknown-finding-scope-fails-the-gate-test` sets `:edited-line` and gets the refusal.
4. The existing scope tests run with `:edited-forms`, so they keep covering the old reading.
5. `load-governance-config-policy-judge-test` and the digest test check the shipped default and its digest.
6. Undoing each part on its own fails at least one test: the reading, the deletion-only forms, the refusal of an
   unknown value, the message, and the narrowing inside written forms.
