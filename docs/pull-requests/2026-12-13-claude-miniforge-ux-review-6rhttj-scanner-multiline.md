<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(compliance-scanner): honour `:multiline?` on positive content-scan rules

## Overview

The compliance scanner now matches a positive content-scan rule against the
whole file when the rule sets `:rule/detection :multiline? true`. Before, it
matched every such rule line by line. A pattern that needs to see past one
line could not work.

## Motivation

The bb-over-shell rule (dewey 740) is the one positive `:multiline?` rule
today. Its pattern flags a shell or Python shebang only when the file never
mentions `bb`:

```text
\A#![^\n]*\b(bash|sh|zsh|python[0-9.]*)\b(?![\s\S]*\bbb\b)
```

Line by line, the lookahead only sees the shebang line. Every shell script was
flagged, including the thin bb shims the rule permits.
`policy-pack`'s own detector already honours `:multiline?`.
The scanner dropped the key when it built its rule config.

Measured on this repo's five `.sh` files with the compiled standards pack:

| | Files flagged |
|---|---|
| Line by line (before) | 3 |
| Whole file (after) | 1 |

`examples/demo/run-demo.sh` invokes `bb` and is no longer flagged.
`examples/demo-polyglot-repo/scripts/setup.sh` never mentions `bb` and is still
flagged by the pattern; the rule's `excludeGlobs` skip it in a real scan.

## Changes in Detail

| File | Change |
|---|---|
| `policy-pack/.../interface/checking.clj`, `policy-pack/.../interface.clj` | Expose `any-pattern-matches-multiline?` as an interface pass-through |
| `compliance-scanner/.../scan_pack_config.clj` | `pack-rule->detection-config` carries `:multiline? true` into the rule config. The suggest function is `first-match-replacement`, a named helper that works in the match's line or file |
| `compliance-scanner/.../scan_content.clj` | New `whole-content-matches`; `violations-for-positive-rule` uses it when the rule sets `:multiline?`, passes the suggest function the text it matched in, and records the match's `:column` |
| `compliance-scanner/.../classify.clj` | A match that spans lines, or a suggestion equal to its match, is never auto-fixable |
| `compliance-scanner/.../execute_patch.clj` | A line patch lands at the violation's `:column`; same-line patches run right to left. `patch-file-content` returns `{:content :applied}`, and `patch-file!` returns the applied violations |
| `compliance-scanner/.../execute.clj` | `patch-tasks!` keeps only the violations that changed a file, and only the files they changed |
| `compliance-scanner/.../schema.clj` | `Violation` documents the optional `:column` |
| `compliance-scanner/test/.../scan_content_test.clj` | New tests with the real 740 pattern, a scan-to-classify test, suggestion-context tests, and scan-to-patch tests |
| `compliance-scanner/test/.../execute_test.clj` | Patch placement by column; which violations count as applied, in memory and on disk |
| `compliance-scanner/test/.../classify_test.clj` | The two guards apply to line replacements only |

A whole-file match can cross a line break, but the patcher replaces text
within one line. `execute` counts every auto-fixable violation as fixed. So
`classify` now leaves a match that spans lines for review, whatever the
rule's `autoFixable` says.

The suggestion used to come from running the pattern again on the matched
text alone. There a lookaround or an alternation can match differently.
`first(?=\nsecond)` found no match, so the suggestion equalled the match.
`first(?=\nsecond)|i` matched the `i`, so it suggested `fjoinedrst`. A
per-line rule had the same gap before this PR. The suggestion is now
computed in the text the rule was matched against: the line, or the whole
file for a `:multiline?` rule. It is the replacement for that first match.

A replacement can still rebuild the match from its own groups. `classify`
leaves a suggestion that equals its match for review, because applying it
changes nothing while `execute` counts it fixed.

The patcher replaced the first occurrence of the matched text on the line.
That is not always the match: `foo(?=\nbar)` on `foo foo\nbar` matches the
second `foo`, and `\bfoo\b` on `xfoo foo` matches the second word. A
content-scan violation now carries the match's 1-based `:column`. The patcher
replaces at that column, and only when the line still holds the matched text
there. Patches on one line run right to left, so an earlier column stays
valid. A violation without a `:column` is patched as before.

The patcher skips a patch when the line no longer holds the matched text,
at its column or at all. A skipped patch was still counted as fixed.
`patch-file!` returned the file path whatever happened, and `execute`
counted every violation it passed in. `patch-file-content` now returns the violations
that changed the content with the content, and `patch-file!` returns them.
`execute` counts and documents only those, and leaves out a file none of
them changed. When no file of a rule changes, it opens no PR for that
rule, as it already did when every file was refused.

Both guards apply only to line replacements. A prepend or append patch
writes its `:remediation-template` and reads neither the match nor the
suggestion, so neither guard holds it back. A nil suggestion is not
checked.

A `:multiline?` rule reports only its first match in a file, as
`any-pattern-matches-multiline?` does for the policy gate. Rule 740 has
at most one match per file, because its pattern anchors on the shebang. A
rule that can match several times per file reports one match per scan.

No current rule is affected: 740 declares no replacement.

Negative-mode rules were already whole-file, so the Kubernetes pack's
`:multiline?` negative rule is unchanged. The diff scan (`scan-diff-rule`)
still matches line by line; a diff has no whole file to match against.

## Testing Plan

- New tests:
  - The config keeps `:multiline?`, or omits it when the rule has none.
  - A bb shim yields no violation; a plain script yields one at line 1.
  - Without `:multiline?` the shim is flagged, the old behaviour.
  - An auto-fixable rule whose match crosses a line break is classified for
    review. This test fails without the `classify` change.
  - A match that needs its lookahead, and an alternation whose other
    branch matches inside the matched text, both get the replacement for
    the match. These tests fail on the old suggestion code, which gave
    `first` and `fjoinedrst`.
  - A match on the second of two equal words, whole-file or per-line, is
    patched at that word. Against the old code these give `joined foo` and
    `xjoined foo`.
  - The patcher replaces at the column, leaves a line alone when the column
    no longer holds the text, and applies two patches on one line.
  - A patch is skipped, and not counted as applied, when its column no
    longer holds the text. The same holds when its text is not on its line,
    it has no suggestion, or its line is past the end.
  - On disk, a file whose only patch is skipped is left out of the patched
    files. A patched file lists only the patches that applied. On the old
    code the skipped file and its patch were both counted.
  - A prepend or append violation stays auto-fixable when its match spans
    lines or equals its suggestion. A line replacement does not. The
    template test fails if the guards apply to every violation.
- All 61 `policy-pack` and `compliance-scanner` test namespaces: 478 tests, 0 failures.
- `bb pre-commit` passes, including `poly check` and stratum-lint.

## Deployment Plan

None. The change ships with the next release of the scanner.

## Related Issues/PRs

None.

## Checklist

- [x] Tests for the new path and the old one
- [x] `bb pre-commit` passes
- [x] PR doc
