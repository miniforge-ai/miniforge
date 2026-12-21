<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: load the UI rules when UI files change

## Overview

The shared standards now carry a UI restraint rule (dewey 060) and a web
console section in `design/ux-miniforge.md`. Nothing put either in front of
an agent editing this repo's UI. This PR bumps the standards submodule to
the commit that adds them. It adds a path-scoped `.claude/rules/ui.md` that
Claude Code loads when a view, style, script or message catalog is touched,
and it regenerates the policy pack.

## Motivation

The `design/*.md` guides were never injected into agent prompts, and the
pinned standards predate dewey 060. An agent changing the web dashboard
or the TUI saw neither rule.

## Changes

| File | Change |
|------|--------|
| `standards/miniforge` | `72f451d` → `ab861d1`: adds dewey 060 and the web console section (#152), the Ruby rules 280 and 281 (#149), the 060 dashboard glob and 740 shim fix (#153), and 740's `excludeGlobs` (#154) |
| `.claude/rules/ui.md` | New. Its `paths` cover CSS, HTML, JS, ClojureScript, the web dashboard, the TUI engine and views, the CLI's `tui.clj` and web components, and `messages/*.edn`. It points to dewey 060 and the web console section and summarizes them as a checklist. |
| `components/policy-pack/.../mdc_compiler/rule_config.clj` | `build-detection-config` compiles `detection.multiline: true` to `:multiline? true`, which `detect-content-scan` already honors. |
| `components/policy-pack/.../mdc_compiler.clj`, `schema_types.clj` | The compiler reads `excludeGlobs` into `:rule/applies-to :exclude-globs`, a new optional `RuleApplicability` field. |
| `policy-pack` `registry/support.clj`, `applicability.clj` | `artifact-matches-globs?` takes the exclude globs: a path is in scope when it matches a file glob (or there are none) and no exclude glob. Both gate paths, `rule-applies-to-artifact?` and `rule-applies?`, pass them. |
| `compliance-scanner` `scan_pack_config.clj`, `semantic-analyzer` `selection.clj`, `changed_files.clj` | The scanner's file predicate and the semantic analyzer's file selection skip excluded paths too. |
| `policy-pack` `external/diff.clj`, `detection.clj` | `parse-pr-diff` marks a file that existed `:artifact/partial-content?`, because its content is only the added lines. `detect-content-scan` skips a `:multiline?` scan on such an artifact. |
| `components/phase/resources/packs/miniforge-standards.pack.edn` | Regenerated with `bb standards:pack`. It gains `:std/ui-restraint`, `:std/ruby-rails`, `:std/ruby-stratified-files` and `:std/pr-merge-gate`, and 740 gains `:exclude-globs`. |
| `agents.md` | The PR Merge Gate section said the pinned standards lack `workflows/pr-merge-gate.mdc`. After this bump they include it, so the section now points to that file and keeps its summary. The quick-reference table gains a row for UI changes. |

## Behavior change: dewey 740 now blocks

At `72f451d`, `bb-over-shell` (740) declared its content scan and
`hard-halt` in nested YAML. The compiler reads only dotted keys, so the
pack held it as a `:custom`, `:audit` rule. #149 rewrote the keys in
dotted form, so after this bump the scan runs and a match fails the gate.

Per line, that scan flagged every shell shebang, including the thin `bb`
shims the rule permits. #153 makes it a whole-file scan that flags a
script only when its text never mentions `bb`. This PR teaches the
compiler the `detection.multiline` key that #153 uses. A plain shell or
Python script under `scripts/`, `tools/` or a `*.sh` glob now halts the
gate. A shim or a `bb` bootstrap does not.

The rule also exempts fixtures, naming `examples/demo-polyglot-repo/`, whose
`scripts/setup.sh` is a bash script with no `bb`. A glob list can only
include paths, so #154 adds `excludeGlobs` to 740: the demo polyglot repo,
`fixtures/**` and `**/fixtures/**`. This PR honors the key wherever a
rule's globs are checked, so the gate no longer halts on those fixtures.
The rest of `examples/` is still in scope.

External PR evaluation (`evaluate-external-pr`, which the operator's
re-evaluate runs on `gh pr diff`) sees only a file's added lines. A
shim edit that changes the shebang and leaves `exec bb` as context
would read as a script with no `bb` and halt. A whole-file scan now
skips an existing file's added lines and still runs on a new file, whose
added lines are the whole file. This also stops the kubernetes pack's
negative `require-resource-limits` scan firing on every edit to an
existing manifest that leaves its limits unchanged. In exchange, an
edit to an existing manifest or script is not judged by a whole-file
rule on this path.

The compliance scanner still matches per line and ignores `:multiline?`,
so it reports shims as 740 findings. It reports, it does not block; that
fix is separate.

## Testing

- `bb standards:pack` compiled every rule with no failures.
- `bb pre-commit` ran on each commit.
- `rule_config_test` compiles the 740 rule through `mdc->rule` and runs
  `detect-content-scan`: a bash script with no `bb` is flagged and a
  `bb` shim passes. Without `detection.multiline`, the shim is flagged.
- `standard_packs_test` reads the shipped pack. Its 740 rule hard-halts,
  flags a plain bash script and passes a shim. The demo fixture and a
  nested `fixtures/` script are out of scope; `examples/demo/run-demo.sh`
  and `scripts/build.sh` are in scope.
- New exclusion tests: `mdc_compiler_test` (the key compiles),
  `applicability_paths_test` (both gate paths), `scan_pack_config_test`
  (the scanner) and `selection_test` (the semantic analyzer).
- `standard_packs_test` runs the shipped 740 rule through
  `evaluate-external-pr`: a shebang-only shim edit passes and a new
  script with no `bb` is blocked. It and a partial-content case in the
  resource-limits test fail without the `detection.clj` change.
  `external_test` checks which files `parse-pr-diff` marks partial.
- The policy-pack, compliance-scanner and semantic-analyzer suites pass
  with no failures.
- The pack entries were checked by id. The merge-gate summary in
  `agents.md` was compared with the shared rule; it is a subset with no
  conflicting statement.
