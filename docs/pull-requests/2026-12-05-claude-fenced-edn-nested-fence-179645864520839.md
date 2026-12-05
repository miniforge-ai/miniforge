<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a fenced code sample in an EDN string no longer ends the block

## Overview

The reviewer, releaser and implementer parsers find their EDN map in a
fenced block with `#"```(?:clojure|edn)?\s*\n([\s\S]*?)\n```"`. The lazy
body ends at the first line that starts with a fence. When a string in the
map quotes a fenced code sample, that line is inside the string, so
`edn/read-string` gets a truncated map, throws, and the parser returns nil.

The three parsers now share `patterns/edn-fenced-form`, which captures
everything after the opening fence. `edn/read-string` reads one form and
stops at its last character, so the map is read whole and the closing fence
and any later text are ignored.

## Motivation

Linux dogfood loop, run 10 of `n04-kubernetes-diff-parsing` on 215a2a7. Task 1
passed verify on round 3 and went to review with 3 of 5 redirects left. The
reviewer returned a valid `:changes-requested` map with 7 issues (1
blocking). Several `:suggestion` strings quoted a ```clojure sample, for
example "Use `when-let` to call `re-find` once and bind the result:" followed
by a fenced `(when-let ...)` form.

`parse-review-response` cut the block inside the first such suggestion and
returned nil. The enumeration retry produced the same shape and failed the
same way. The reviewer then recorded a `:rejected` review whose only
blocking issue was "Reviewer LLM output could not be parsed into a review
artifact", with no `:review/issues`. `compute-verdict` found no actionable
feedback and chose `:exhausted`, a work-terminal verdict, so the run failed
without sending the task back to implement.

With this change, the logged reviewer output from run 10 parses to
`:changes-requested` with its 7 issues.

## Changes in Detail

- `patterns/core.clj`, `patterns/interface.clj`: `edn-fenced-form` replaces
  `edn-code-block`. Group 1 is the text after the first clojure, edn or
  untagged fence. `edn-code-block` had no callers (the parsers inlined the
  same regex) and is removed.
- `reviewer/llm_response.clj` (`parse-review-response`), `releaser.clj`
  (`parse-release-response`), `implementer/code.clj` (`try-parse-edn-block`):
  match `edn-fenced-form` instead of the inline lazy pattern. The rest of
  each parser is unchanged.
- `reviewer/llm_response.clj`: the pre-commit stratum autofix regrouped the
  file. Every def gets `^{:stratum n}`, `timeout-only-review?` moves from
  Layer 2 to Layer 1, and the Layer 2 and 3 headings go. The def set and
  every body line are unchanged.

Not changed: `planner.clj`'s `parse-plan-response` has the same lazy
pattern. The file uses 6 layers (stratum-lint SL003, max 3), so the
pre-commit hook rejects any change to it until the namespace is split. That
split is a separate change.

Interface change: the `patterns` interface swaps `edn-code-block` for
`edn-fenced-form`. No brick, base or project referenced `edn-code-block`.

Alternative not taken: finding the matching closing fence by scanning for
fences outside EDN strings. That re-implements string lexing that the EDN
reader already does; reading one form after the opening fence lets the
reader decide where the map ends.

Behavior changes:

- A fenced map whose strings quote a fenced block now parses.
- A fenced map whose closing fence is missing, or not on its own line, now
  parses. Before, the pattern did not match, and the fallback read of the
  whole response failed on the leading fence.
- Each parser still reads only the first fenced block; a first block whose
  first form is not a map still yields nil.
- An empty first block now makes the reader hit the closing fence and
  throw. The reviewer and releaser parsers catch it and return nil,
  as before. The implementer's `try-parse-edn-block` has no catch of its
  own, so `parse-code-response` returns nil without trying its whole-text and
  inline-status fallbacks; before, an empty block fell through to them. A
  malformed first block already behaved this way.

## Testing Plan

- `patterns/interface_test.clj`,
  `test-fenced-form-keeps-a-quoted-fence-inside-the-form`: group 1 of a
  fenced map whose string quotes a fenced sample reads back as the whole
  map.
- `parser_validation_test.clj`, `test-parsers-read-a-map-that-quotes-a-fence`:
  the reviewer, releaser and implementer parsers each return a
  `:changes-requested` review whose suggestion quotes a fenced sample, from a
  fenced block and from one with no closing fence. The fixture text keeps
  the string's newlines raw (`llm-edn`), as the reviewer wrote them.
- Mutation: with `edn-fenced-form` set to the old lazy pattern, all six
  parser assertions fail and the pattern test errors.
- The logged run 10 reviewer output parses to `:changes-requested` with 7
  issues.
- `patterns.interface-test`, `parser-validation-test`,
  `reviewer.llm-response-test`, `response-parsing-test`, `reviewer-test`,
  `implementer-extended-test`, `planner-test`, `releaser-test`: pass.

## Deployment Plan

Merge to main. No configuration or data changes. A process started from a
checkout that includes the change uses it.

## Related Issues/PRs

- #2621: the `:review/reviewer-failed` verdict for a reviewer that returned
  an error. A reviewer response that does not parse still becomes a
  `:rejected` review (`:exhausted` when it has no issues); that is left for a
  separate change.

## Checklist

- [x] One shared pattern for the reviewer, releaser and implementer parsers
- [x] Unused `edn-code-block` removed
- [x] Tests for each parser and the pattern
- [x] Tests fail on the old pattern
