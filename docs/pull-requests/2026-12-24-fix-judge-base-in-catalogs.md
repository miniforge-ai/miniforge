<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge quote cut short inside a catalog string stays on its entry

**Branch:** `fix/judge-base-in-catalogs`

## Overview

The policy gate demotes an LLM-judge finding to a warning when the code it
quotes sits only on lines the change left alone (#3243). For a quote with
part of it left out, `placement/quote-spans` widens each place it matches
to the end of its top-level form, since the code the judge left out may be
the change (#3289). In an EDN message catalog the one top-level map holds
the whole file, so such a quote reached every entry, including the ones
the change wrote, and the finding blocked.

This PR widens a quote whose every ellipsis lies inside a string literal,
with no bracket, brace or parenthesis outside its strings, only to the end
of the catalog entry that holds its end. Code files, and every other EDN
quote, widen as before.

## Motivation

Dogfood of the observe-own-prs spec (2026-12-24) failed verify twice on
:std/localization findings about entries the task never touched. One quoted
`:warn/checkpoint-write-failed "Warning: Could not write the checkpoint for
phase {phase}..."`, an unchanged entry on line 65 of the workflow catalog.
Its place widened to lines 65-271, the end of the catalog's map, which
covered the lines the task appended, so the gate blocked it as the task's
own. Each such failure sends the run back to implement to change code that
is not its task's.

## Changes in Detail

1. `placement/string-elided?`: true when a quote has an ellipsis and,
   outside its string and character literals, neither an ellipsis nor a
   `delimiter`. `literal-token` finds strings (honouring escaped quotes),
   character literals (so `\"` opens no string, while a backslash before
   an ellipsis starts none and leaves the ellipsis in the code) and line
   comments, opened by `;` or `#!`; a comment's text counts as code. Its string repetition is
   possessive: a backtracking one overflows the stack on a string some
   thousands of characters long. A delimiter outside the strings may close
   a collection the judge cut short along with the string, so such a quote
   widens to its top-level form.
2. `placement/entry-units`: for an EDN data file, the spans of its map
   entries, vector elements and collection heads, from
   `edited-forms/form-spans` read as data. `edited-forms/data-file?` is now
   public for it.
3. `placement/quote-spans`: for a string-elided quote, `widened` reads the
   file's entry units instead of its top-level forms; a file that is not
   EDN data, or does not read, falls back to the top-level forms.
   `run-on` and `run-back` are unchanged.

## Testing Plan

1. `placement_test` on a catalog fixture: a string-elided quote widens to
   its entry; one whose end matches at an escaped quote widens to the end
   of the entry holding the rest of the string; an ellipsis between
   entries, or one inside and one outside a string, widens to the top-level
   form; the same quote in Clojure source widens to the top-level form; a
   quote holding the character literal `\"`, and one holding brackets
   outside its strings, widen to the top-level form.
2. `policy_pack_catalog_integration_test`, in `projects/miniforge/test`
   since it commits to a real repository: a finding on an untouched entry,
   its string cut short, warns; the same finding with code left out
   between entries blocks; a finding on the entry the change wrote blocks.
3. Mutants: widening string-elided quotes by top-level forms again fails 4
   assertions; widening every EDN quote by entries fails 3; reading only
   string literals, as the first push did, fails the character-literal
   case; dropping the delimiter check fails the nested-vector case; letting
   a character literal take an ellipsis (`\...`, `\…`) fails both of its
   cases; a backtracking string repetition overflows the stack on the
   8,000-character string case; reading only `;` comments narrows a quote
   holding a `#!` comment with a double quote in it to `[[1 2]]`.
4. On the dogfood catalogs, the line-65 finding's place is now `[65 65]`,
   and the third verify failure's finding, on an entry the task left
   alone, is its own entry's lines.
5. `placement-test`, `edited-forms-test`, `policy-pack-scope-test` and the
   new integration test pass (71 tests, 301 assertions).

## Deployment Plan

None. Gate change; it takes effect on the next run.

## Related Issues/PRs

1. [#3243](https://github.com/miniforge-ai/miniforge/pull/3243), which
   demotes findings on base code.
2. [#3289](https://github.com/miniforge-ai/miniforge/pull/3289) and
   [#3290](https://github.com/miniforge-ai/miniforge/pull/3290), which
   widen quotes with parts left out.

Placement is by line: when two entries share the line a match ends on, the
place runs on to the later one's end. That can keep a finding blocking that
could warn, never the reverse.

Not in this change: the same run's second finding cited line 314 of a
271-line file, quoting an untouched entry on line 226. A finding on no line
of its file blocks by design (`unplaceable-findings-block-test`), so it
still blocks.

## Checklist

- [x] A string-elided quote in EDN data widens only to its entry.
- [x] Every other quote widens as before.
- [x] The git-backed test is in `projects/miniforge/test`.
- [x] Both mutants fail the tests.
