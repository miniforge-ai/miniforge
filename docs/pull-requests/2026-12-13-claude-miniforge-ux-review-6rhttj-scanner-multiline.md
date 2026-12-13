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
| `compliance-scanner/.../scan_pack_config.clj` | `pack-rule->detection-config` carries `:multiline? true` into the rule config |
| `compliance-scanner/.../scan_content.clj` | New `whole-content-matches`; `violations-for-positive-rule` uses it when the rule sets `:multiline?` |
| `compliance-scanner/.../classify.clj` | A match that spans lines, or a suggestion equal to its match, is never auto-fixable |
| `compliance-scanner/test/.../scan_content_test.clj` | New tests with the real 740 pattern, and two scan-to-classify tests |
| `compliance-scanner/test/.../classify_test.clj` | The two guards apply to line replacements only |

A whole-file match can cross a line break, but the patcher replaces text
within one line. `execute` counts every auto-fixable violation as fixed. So
`classify` now leaves a match that spans lines for review, whatever the
rule's `autoFixable` says.

The suggestion is computed by running the pattern again on the matched
text alone. A match that needs its lookaround context, such as
`first(?=\nsecond)`, finds no match there. The suggestion then equals the
match, and the patch would change nothing while `execute` counts it fixed.
`classify` leaves that for review too. This also covers a per-line rule
with lookaround, which had the same gap before this PR.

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
  - A match that needs its lookahead gets an unchanged suggestion and is
    classified for review. This test fails without the `classify` change.
  - A prepend or append violation stays auto-fixable when its match spans
    lines or equals its suggestion. A line replacement does not. The
    template test fails if the guards apply to every violation.
- All 57 `policy-pack` and `compliance-scanner` test namespaces: 446 tests, 0 failures.
- `bb pre-commit` passes, including `poly check` and stratum-lint.

## Deployment Plan

None. The change ships with the next release of the scanner.

## Related Issues/PRs

None.

## Checklist

- [x] Tests for the new path and the old one
- [x] `bb pre-commit` passes
- [x] PR doc
