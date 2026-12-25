<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge finding cited past its file's end warns when its whole quote is the base's

**Branch:** `fix/judge-past-end-warns`

## Overview

The policy gate turns an LLM-judge finding into a warning when the code it
quotes sits only on lines the change left alone. It did so only for a
finding cited on a line of its file; one cited past the last line always
blocked, whatever it quoted (#3290). This PR lets the quote alone place
such a finding, when the judge quoted the code whole.

## Motivation

A finding counts against a change only when the change made the code worse.
In the observe-own-prs dogfood run (2026-12-24), the judge cited line 314
of a 271-line message catalog. Its quote was one whole entry, on line 226,
which the task never touched. The gate blocked on it. Findings like it sent
the implementer to edit code outside its task. The operator decided that
such a finding warns, which is what N13-delta says of any finding whose
quoted code sits only on lines the change left alone.

## Changes in Detail

1. `scope/pre-existing?`: a line past the file's last is accepted when the
   quote has no ellipsis (`placement/abridged?`). Every other condition
   still applies: the file holds the quote, no place holding it is on a line
   the change touches, and the cited line is not one either. The last
   matters past the end too: a removal at the end of a file touches the line
   after the last.
2. `unplaceable-findings-block-test` no longer expects a whole quote of
   untouched code cited past the end to block. No line, and line 0, still
   do.

These still block when cited past the end:

1. A quote with part left out, since the code left out may be the change.
2. A quote the file does not hold, or no quote.
3. A quote held on any line the change touches.
4. Every such finding under
   `[:policy-judge :policy-judge/finding-scope] :edited-forms`, which
   demotes nothing by its quote.

The warning names the line the judge cited, which the file does not have.

## Testing Plan

1. `policy_pack_catalog_integration_test`, in `projects/miniforge/test`
   since it commits to a real repository (0.5 to 2.7 s a test): a whole
   quote of an untouched entry cited past the end warns; one cut short,
   one of the entry the change wrote, one the file does not hold, and a
   finding with no quote block; so does one cited on the line after the
   last where the change removed an entry, while the same quote cited
   further on warns.
2. Mutants: requiring a line of the file again fails 3 assertions;
   accepting any quote past the end fails 2; checking the cited line
   against the touched lines only inside the file fails 1.
3. On the dogfood run's catalog, the quote's one place is line 226, and it
   has no ellipsis.
4. `policy-pack-scope-test`, `placement-test` and the integration test pass
   (39 tests, 206 assertions).

## Deployment Plan

None. Gate change; it takes effect on the next run.

## Related Issues/PRs

1. [#3290](https://github.com/miniforge-ai/miniforge/pull/3290), which made
   every finding cited past the end block.
2. [#3301](https://github.com/miniforge-ai/miniforge/pull/3301), the fix for
   the same run's other false findings.

## Checklist

- [x] A whole quote of untouched code, cited past the end, warns.
- [x] Every other finding cited past the end blocks.
- [x] The new git-backed tests are in `projects/miniforge/test`.
- [x] Each mutant fails a test.
