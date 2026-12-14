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
`i18n.js` already does.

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

Behaviour is unchanged for every value that holds no `{token}`.

## Testing Plan

- `messages.interface-test` and `messages.missing-key-test`: 5 tests,
  15 assertions, 0 failures. With `core.clj` from main, the new test
  fails.
- `bb pre-commit` passed.

## Deployment Plan

No migration or configuration change.

## Related Issues/PRs

Found while adding a PR title to the Merge Next confirmation in the web
console.

## What remains

Two more copies of the old loop remain. Each needs the same change:

- `bases/cli/src/ai/miniforge/cli/messages/rendering.clj`,
  `render-string`.
- `components/buzzword-bingo/src/ai/miniforge/buzzword_bingo/messages.cljc`,
  `substitute`.

## Checklist

- [x] One-pass substitution in `messages/t`
- [x] Test fails on main, passes here
- [x] `bb pre-commit` passed
