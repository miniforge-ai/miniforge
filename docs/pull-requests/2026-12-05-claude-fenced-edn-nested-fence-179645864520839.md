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

The three parsers now share `edn-response/read-response-map`. It reads the
whole response as EDN first; when that is a map, it is the result, whatever
its strings quote. Otherwise it reads one form after the first fence, using
the new `patterns/edn-fenced-form`, which captures everything after the
opening fence. `edn/read-string` reads one form and stops at its last
character, so a fenced map is read whole and the closing fence and any later
text are ignored. Each parser then applies its own check: none for the
releaser and implementer, well-formed issues for the reviewer.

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
- New `agent/edn_response.clj`: `read-response-map` takes a predicate and
  the response. The map is the whole response's first form when that is a
  map, else the first form after the first fence when that is a map. It
  returns the map if the predicate accepts it, else nil. A read that throws
  yields no map (caught with `try+`); a non-string response gives nil. A
  bare map the predicate rejects gives nil; the fenced form is not tried,
  since any fence in it is inside one of its strings.
- `reviewer/llm_response.clj` (`parse-review-response`), `releaser.clj`
  (`parse-release-response`), `implementer/code.clj` (`parse-code-response`)
  call `read-response-map`. The implementer keeps its inline-status
  fallback after it; its `try-parse-edn-block` and `try-parse-raw-edn` are
  removed, and its catch is now `try+`, as clojure-exception-handling (211)
  asks of an edited catch site in a component that uses slingshot. The
  reviewer and releaser no longer require `clojure.edn` or `patterns`.
- `reviewer/llm_response.clj`: the pre-commit stratum autofix regrouped the
  file. Every def gets `^{:stratum n}`, `timeout-only-review?` moves from
  Layer 2 to Layer 1, and the Layer 2 and 3 headings go. The def set and
  every body line other than `parse-review-response` are unchanged.

Not changed: `planner.clj`'s `parse-plan-response` has the same lazy
pattern. The file uses 6 layers (stratum-lint SL003, max 3), so the
pre-commit hook rejects any change to it until the namespace is split. That
split is a separate change. `tester.clj`'s `parse-test-response` uses its
own lazy pattern and is also left as is.

Exception handling: `read-map` is the one catch site. It wraps only
`edn/read-string`, library code that throws on malformed text, applied to
LLM output, and it replaces the catch each parser had. A failed read gives
nil, the parsers' existing no-map result, which their callers in
`result-boundary` branch on. Returning anomalies instead would change those
callers and is not part of this fix.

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
- A bare map whose strings quote a fenced block now parses whole. Before,
  the pattern could match inside the string and the parser read the quoted
  sample, which gave nil or, for a quoted map, that map. A bare review the
  issue check rejects now gives nil; before, a fenced map quoted in it
  could be returned instead.
- A response that starts with a map now yields that map (or nil, if the
  reviewer's check rejects it) even if a fenced block follows. Before, the
  fenced block's map won.
- When the first fenced block does not hold a map (empty, malformed, or
  another form), the reviewer and releaser return nil, as before. The
  implementer now tries its inline-status fallback in that case; before, a
  malformed first block threw past it.

## Testing Plan

- `patterns/interface_test.clj`,
  `test-fenced-form-keeps-a-quoted-fence-inside-the-form`: group 1 of a
  fenced map whose string quotes a fenced sample reads back as the whole
  map.
- `parser_validation_test.clj`, `test-parsers-read-a-map-that-quotes-a-fence`:
  the reviewer, releaser and implementer parsers each read three
  `:changes-requested` reviews whose suggestion quotes a fenced sample (a
  ```clojure form, a```bash sample ending in a fence line and a newline,
  and an ```edn map), bare, fenced, and fenced with no closing fence. The
  fixture text keeps the string's newlines raw (`llm-edn`), as the reviewer
  wrote them.
- `parser_validation_test.clj`,
  `test-reviewer-rejects-a-bare-review-without-reading-its-strings`: a bare
  review with a line-0 issue whose suggestion quotes a fenced map parses to
  nil.
- Mutations, each reverted:
  - read the fenced form whenever the pattern matches, the whole response
    only when it does not (the shape before this change): 9 bare-map
    assertions and the reviewer rejection test fail;
  - try the fenced form before the whole response: the 3 bare quoted-map
    assertions and the reviewer rejection test fail;
  - try the fenced form when the predicate rejects the bare map: the
    reviewer rejection test fails;
  - set `edn-fenced-form` to the old lazy pattern: 18 fenced assertions
    fail and the pattern test errors.
- The logged run 10 reviewer outputs (the first review and the enumeration
  retry) each parse to `:changes-requested` with 7 issues.
- `patterns.interface-test`, `parser-validation-test`,
  `reviewer.llm-response-test`, `response-parsing-test`, `reviewer-test`,
  `implementer-extended-test`, `implementer-test`, `planner-test`,
  `releaser-test`: pass.

## Deployment Plan

Merge to main. No configuration or data changes. A process started from a
checkout that includes the change uses it.

## Related Issues/PRs

- #2621: the `:review/reviewer-failed` verdict for a reviewer that returned
  an error. A reviewer response that does not parse still becomes a
  `:rejected` review (`:exhausted` when it has no issues); that is left for a
  separate change.

## Checklist

- [x] One shared reader for the reviewer, releaser and implementer parsers
- [x] A bare map decides the result before any fence is matched
- [x] Unused `edn-code-block` removed
- [x] Tests for each parser and the pattern
- [x] Tests fail on the old pattern and on fenced-first ordering
