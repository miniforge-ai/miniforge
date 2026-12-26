<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(redaction): a quote escaped inside a string is still a quote

**Branch:** `fix/redaction-escaped-quotes`
**Base:** `main`

## Overview

Redaction and the `:no-secrets` gate now read an escaped quote (`\"`) around a
credential's value as a quote. A shell variable in escaped quotes is no longer
reported as a secret, and a secret in escaped quotes is now replaced.

## Motivation

A dogfood run failed the `:no-secrets` gate on this line of an existing test,
which the change had only moved:

```clojure
(is (str/includes? script "MINIFORGE_MODEL_TOKEN=\"$mf_model_token\" exec"))
```

The value is a variable reference, which the patterns leave out. The pattern for
unquoted values accepted `"` before the `$` but not `\"`, so it took the backslash
for the value and reported it.

The same mistake hid real values. In `GH_TOKEN=\"abc\"` only the backslash was
replaced, and `abc` stayed in the text. Text of this form is common in logs, where
a command or a JSON document sits inside a JSON string.

A third fault was in the same patterns. A quoted value of 50,000 characters
overflowed the stack, so redaction threw instead of replacing it.

## Changes in Detail

1. **The two patterns for a value in quotes** accept `\"` and `\'` as the opening
   quote and end the value at the same escaped quote. A bare quote ends the string
   around the value, so the value ends there too. In
   `(str "GH_TOKEN=\"" value "\"")` nothing is reported, because the value is not in
   the string. An escape inside the value, such as `\\n`, counts as one character
   of the 8 that the second pattern asks for, as it does in bare quotes. For a
   value in bare quotes nothing changes.
2. **Their repeat is possessive**, so a long value no longer overflows the stack.
3. **The pattern for a value without quotes** accepts an escaped opening quote, and
   leaves the backslash of an escaped quote after the value in place.
4. **The `x-access-token` pattern** leaves that backslash in place too.
5. **A credential's name** may be followed by an escaped quote, as in
   `{\"refresh_token\": \"abc\"}`.

## Known limits

The patterns read one level of escaping. A quote escaped twice, `\\\"`, as in JSON
inside JSON inside JSON, is still not read as an opening quote.

Code between two strings, as in `'password = \"' + value + '\"'`, is reported as a
value. The same code with bare quotes was reported before. A pattern cannot tell it
from a password that starts with `' +`, and missing one is worse than a false alarm.

## Testing Plan

1. `credential_assignment_test.clj` has 34 new rows and one new test for long
   values. Each row checks redaction and detection. With main's patterns, the file
   has 76 failures and 3 errors; with these it passes.
2. All 39 tests of the component pass under Babashka.
3. 40 changes that each break one part of the patterns were tried. The tests
   caught every one.
4. Every tracked file was scanned with the old and the new patterns. Outside this
   component, one line is no longer reported, the one above. Six are new, all of
   them test data that stands for a secret, such as `password = \"hunter2xyz\"`.
5. The old and new patterns were compared on 150,000 random strings of quotes,
   backslashes and text. No text that the old ones hid was left by the new ones,
   and without an escaped quote the results were the same.
6. 150,000 random assignments in bare double quotes were compared with their copies
   inside a string. The new patterns gave each pair the same result.

## Deployment Plan

Merge. No configuration or data changes.

## Related Issues/PRs

- [#2171](https://github.com/miniforge-ai/miniforge/pull/2171) added these patterns.
- [#2230](https://github.com/miniforge-ai/miniforge/pull/2230) made `:no-secrets`
  scan the files a run writes.

## Checklist

- [x] Tests cover both the reported values and the ones left alone
- [x] Each new test fails with the old patterns, except the ones that guard cases
      that already worked
- [x] clj-kondo and stratum lint pass
