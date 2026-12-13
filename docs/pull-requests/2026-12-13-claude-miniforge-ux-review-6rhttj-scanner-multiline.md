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
| `compliance-scanner/test/.../scan_content_test.clj` | New tests with the real 740 pattern |

Negative-mode rules were already whole-file, so the Kubernetes pack's
`:multiline?` negative rule is unchanged. The diff scan (`scan-diff-rule`)
still matches line by line; a diff has no whole file to match against.

## Testing Plan

- New tests:
  - The config keeps `:multiline?`, or omits it when the rule has none.
  - A bb shim yields no violation; a plain script yields one at line 1.
  - Without `:multiline?` the shim is flagged, the old behaviour.
- All 57 `policy-pack` and `compliance-scanner` test namespaces: 442 tests, 0 failures.
- `bb pre-commit` passes, including `poly check` and stratum-lint.

## Deployment Plan

None. The change ships with the next release of the scanner.

## Related Issues/PRs

None.

## Checklist

- [x] Tests for the new path and the old one
- [x] `bb pre-commit` passes
- [x] PR doc
