<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge quote of part of a token still counts as a quote of the change

**Branch:** `fix/judge-partial-quote`
**Base:** `main`

## Overview

A judge finding that cites a form the change left alone, and quotes only part
of a token on a line the change wrote, blocks again.

## Motivation

The verify policy gate turns a judge finding into a warning when it cites a
line outside the forms the change edits, unless the code it quotes is on an
edited line. #3390 made a place hold a quote only with the tokens at its ends
whole. A quote that stops inside a token then has no place in the file, so the
gate judged the finding by its cited line alone, and it warned.

For example, a change writes `(purge-files! id)` in `remove-account`. A finding
that cites `lookup`, which the change left alone, and quotes `(purge` blocked
before #3390 and has warned since.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/policy_pack/placement.clj` | `quote-spans` takes an option, `:inside-tokens?`. With it, the ends of the quote may stop inside a longer token. Without it, the result is what it was. |
| `gate/policy_pack/scope.clj` | When no place holds a quote whole, `outside-change?` looks for places that hold it inside longer tokens. |
| `gate/judge_fixtures.clj` (test) | `check-change` takes the finding scope, `:edited-lines` unless given. |

Which lines such a place must be on follows the `:policy-judge/finding-scope`
setting:

1. Under `:edited-lines`, the default, it must be on a line the change touches
   in a form it edits. Part of a token on any other line of an edited form still
   warns, as the same quote with whole tokens does. So does one in a form that
   only gained its stratum label (found by Copilot).
2. Under `:edited-forms`, any line of an edited form counts.

What stays as it was:

1. A quote held whole anywhere in the file is placed only there, so `(try`
   beside `(try+` still warns.
2. A finding cited inside an edited form that quotes part of a token blocks.
   `pre-existing?` is unchanged.
3. A quote the file does not hold at all warns when its cited line is outside
   the edited forms.

`outside-change?` only gained a condition, so no finding that blocked before
this change warns after it.

## Testing Plan

1. `policy_pack_partial_quote_integration_test` runs the gate on a real
   repository: part of a token on the line the change wrote, at either end and
   across two lines; on an untouched line of the edited form, under both
   settings; in a form that only gained a label, under both settings; cited in
   the edited form; and a quote the file does not hold.
   It is under `projects/miniforge/test` because each test takes over 100 ms.
2. `placement_test` covers the new option.
3. Eight test namespaces that cover the policy pack pass under Babashka: 79
   tests, 367 assertions. CI runs the rest.
4. Each of these nine breakages fails a test: no partial match; the wrong lines
   under either setting; touched lines outside the edited forms; `pre-existing?`
   placing a partial quote; a partial match when a whole one exists; the option
   ignored for the quote's ends or for each line's ends; and two-argument
   `quote-spans` matching inside tokens.

## Deployment Plan

Merge. No configuration changes.

## Related Issues/PRs

1. #3390 added the whole-token match.

## Checklist

- [x] Tests added
- [x] Breakages caught by the tests
- [x] Lint and stratum lint clean on the changed files
- [x] No configuration change
