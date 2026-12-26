<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(messages): substitute message params in one pass

## Overview

`messages/t` replaced a template's `{name}` tokens one param at a time.
A value that held another param's token was rewritten when that param's
turn came. It now substitutes in one pass, as the browser translator
`i18n.js` already does. The CLI and buzzword-bingo kept their own copies
of the same loop; they get the same change.

## Motivation

Message params often carry text other people write: PR titles,
repository names, error messages. With

```clojure
(t catalog :fleet/merge-next-confirm
   (array-map :title "{repo} {number}" :repo "acme/app" :number 12))
```

the old loop put the title in first. The `repo` and `number` steps then
replaced the tokens inside it, so the message misquoted the title. The
result depended on the order of the params map. Values are escaped where
they reach HTML, so this was wrong text, not injection.

## Changes in Detail

- `messages/core.clj`: a private `substitute` replaces every `{name}`
  token in one `str/replace` pass over the template. Text a value brings
  in is never scanned again. A token with no param stays as written, and
  a nil value becomes the empty string, as before. `t` calls it.
- `interface_test.clj`: `t-substitutes-in-one-pass` covers a value that
  holds other tokens, a token with no param, a nil value, and a value
  with `$1` and `\0`.

- `cli/messages/rendering.clj`: `render-string` makes the same change.
  `messages_test.clj` adds `placeholders-are-substituted-in-one-pass-test`.
- `buzzword_bingo/messages.cljc`: `substitute` makes the same change. It
  is `.cljc`; `clojure.string/replace` with a regex and a function
  behaves the same in ClojureScript. `messages_test.cljc` adds a case to
  `test-catalog-lookup` with the real `:report/tally-many` template.

Behaviour is unchanged for every value that holds no `{token}`.

## Testing Plan

- `messages.interface-test`, `messages.missing-key-test`,
  `cli.messages-test` and `buzzword-bingo.messages-test` on the JVM:
  11 tests, 34 assertions, 0 failures.
- With each source file from main, its new test fails.
- `bb pre-commit` passed before each commit. Commit budgets were 30 and
  43 lines; `bb pr-budget`: 79 of 600 lines.

## Deployment Plan

No migration or configuration change.

## Related Issues/PRs

Found while adding a PR title to the Merge Next confirmation in the web
console.

## Checklist

- [x] One-pass substitution in `messages/t`, the CLI and buzzword-bingo
- [x] Each new test fails on main, passes here
- [x] `bb pre-commit` passed
