<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): scope judge findings to the record methods a change edits

## Overview

The policy gate blocks only on LLM-judge findings inside the units a change
edits (`gate.edited-forms`). In Clojure source a unit was a whole top-level
form, so a one-line edit to a `defrecord` header put every method body of the
record in scope. This PR splits `defrecord`, `deftype`, `extend-type` and
`extend-protocol` forms into a head unit plus one unit per protocol, type and
method. A method's context is the form's head symbol, its name and the
protocol or type listed before it, not the head's source, so a field added to
a record leaves its methods unedited.

## Motivation

In dogfood run 45 (`ariadne-run-identity-threading`) one task added one field
to `BaseAgent` in `components/agent/src/ai/miniforge/agent/core.clj`. The
record spans lines 218-318 on main, so the whole record became edited, and
policy-verify denied pre-existing items inside its method bodies. To clear
them the implementer changed what `invoke` and `repair` return, which broke a
pre-existing test; the next round rewrote that test to agree. The new result
shape then forced an edit to `DefaultExecutor`, a second record, whose method
bodies came into scope the same way. The task never passed verify.

The operator decision for this finding: scope methods by record name plus
protocol, not by the field vector.

## Changes in Detail

1. `components/gate/src/ai/miniforge/gate/edited_forms/methods.clj` (new):
   - `method-forms`: the head symbols that split, with the number of elements
     before the first protocol, type or method.
   - `method-units`: the head unit (from the form's start to the end of its
     name or fields) and one unit per element after it, with helpers
     `element-bounds`, `method?`, `listed-under` (the protocol or type each
     method is listed under) and `spec-unit`.
   - A namespace of its own because `edited_forms.clj` already uses its three
     layers: in that file the helpers took it to six (SL003).
2. `components/gate/src/ai/miniforge/gate/edited_forms.clj`: `unit-bounds`
   gives a top-level form's `method-units` when it has them. Namespace,
   `unit-bounds` and `form-spans` docstrings describe the new units.
3. `policy_pack.clj`, `policy_pack/scope.clj`, `policy_pack_scope_test.clj`:
   docstrings now say findings are scoped to "the forms the change edits"
   rather than "top-level forms", which was already inexact for EDN entries.
4. `edited_forms_test.clj`: a record fixture and an `extend-protocol` fixture,
   with tests for the units and contexts `form-spans` gives, and for:
   - a field added to a record,
   - an edited method,
   - a removed last method,
   - a renamed record,
   - a protocol inserted above a method,
   - the same method text listed under a new type.

Unchanged: a form wrapped in a top-level reader conditional
(`#?(:clj (deftype ...))`) stays one unit, as before. `reify`, `defprotocol`
and `extend` are not split.

## Testing Plan

1. `ai.miniforge.gate.edited-forms-test` and
   `ai.miniforge.gate.policy-pack-scope-test`: 46 tests, 94 assertions, 0
   failures.
2. All 24 `ai.miniforge.gate.*-test` namespaces: 277 tests, 1007 assertions,
   0 failures.
3. Replay of the run 45 change: adding a field to `BaseAgent` on main gives
   `edited-lines` = `#{218}`. Before this change the edited unit was the whole
   record, lines 218-318. `form-spans` now gives that record 10 units: its
   head, 2 protocols and 7 methods.
4. clj-kondo and `bb lint:stratum` clean on the changed files.

## Deployment Plan

Ships with the gate component. No configuration or data migration.

## Related Issues/PRs

1. Dogfood finding 82 (judge scope granularity).
2. #2649 and #2626 split EDN vectors and maps into units by the same
   base-vouching rule.

## Checklist

- [x] Tests added for each new unit shape
- [x] Docstrings updated where they described the old scope
- [x] PR document added
