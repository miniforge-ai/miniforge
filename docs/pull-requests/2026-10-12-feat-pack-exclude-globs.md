<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(pack): one glob matcher for a rule's path scope

## Overview

Main's standards bump (#2688) shipped `:rule/applies-to :exclude-globs`: the schema field, the `excludeGlobs`
compiler support, and exclusion at each consumer. Each consumer still matches globs its own way. The workflow gate
and delivery use policy-pack's regex `glob-matches?`. The compliance scanner and the semantic judge use `java.nio`
`PathMatcher`. This PR makes one predicate decide a rule's path scope for all of them. It also makes that matcher
implement the glob syntax the rule format documents.

## Motivation

The two matchers disagree on `**/`. `PathMatcher` needs at least one directory there; policy-pack's matcher, and
the `meta/rule-format` text, take zero or more. So one declared scope means two things:

1. `:exclude-globs ["**/*.sh"]` excludes a root-level `build.sh` at the gate but not in a scan.
2. A rule with no file globs falls back to `**/*` in the judge, which skips every root-level file. The gate counts
   the rule as applicable to those files and reports it `:passed`, though nothing judged them.
3. `**/views/**/*.clj` misses `views/edn.clj`, and `work/**/*.spec.edn` misses `work/x.spec.edn`, in the scanner
   and the judge only.

Before this PR the regex matcher also lacked `?`, `{a,b}` and `[abc]`. `meta/rule-format` uses brace globs in its
own examples, and a pattern using one matched nothing.

## Changes in Detail

1. **`policy-pack/glob` (new).** One left-to-right translation of `*`, `?`, `**`, `**/`, `{a,b}`, `[abc]` and
   `[!abc]` to a regex, memoized. No wildcard crosses `/` except `**`. A class never matches `/`, negated or not.
   A class containing `/` is rejected, so the pattern matches nothing, as `PathMatcher` refuses it. Inside a
   class every character is literal: `\`, `&`, `^`, `[` and `]` are escaped. Outside a class, `\` makes the next
   character literal, as in `PathMatcher`, so `src/file\?.clj` matches only `src/file?.clj`. A literal outside the
   BMP, such as an emoji, is quoted as one code point rather than two surrogate halves, so it matches itself. An
   uncompilable pattern, including one ending in `\`, matches nothing instead of throwing. A `}` outside a brace
   group is a literal, as in `PathMatcher`, so `a}b` matches `a}b`. The regex is compiled with DOTALL, so `**`
   crosses a newline in a path, which git allows: `vendor/**` excludes `vendor/x<newline>y.js`. The `.mdc`
   frontmatter parser splits an inline array only at commas outside quotes, brace groups and character classes, so
   `globs: ["src/**/*.{clj,cljc}"]` compiles to one glob; it used to split at every comma. A quote opens a
   quoted item only at the item's start, so `[docs/owner's-guide.md, src/**]` is two items; a backslash outside
   single quotes changes no quote or brace state, so `dir/\{x` opens no group; and blank items after the last
   comma are dropped as before, so `["server/",]` is one item and adds no empty `excludePathContains` entry.
2. **`registry.support`.** `glob-matches?` delegates to `glob`. `artifact-matches-globs?` is the one scope
   implementation: an include glob (any path when there are none) and no exclude glob. `rule-applies?` and
   `applicability/rule-applies-to-artifact?` already call it. `path-in-scope?` (new, Layer 2) is its single-path
   form, exported from the `policy-pack` interface.
3. **`compliance-scanner`.** `:file-pred` is `policy-pack/path-in-scope?`. The `java.nio` matcher is gone.
4. **`semantic-analyzer`.** `selection/in-rule-scope?` replaces `file-matches-globs?` and its `PathMatcher`.
   `select-files-for-rule`, `analyze-rule-on-files` and the batched judge's per-file rule choice call it. The
   `["**/*"]` default is gone: no file globs means every path, as at the gate. `selection/relativize` joins path
   elements with `/`, the form `path-in-scope?` matches, so whole-repo selection does not depend on the platform
   separator.
5. **Docs and examples.** The `:exclude-globs` schema docstring, and a rich-comment example in `applicability`.

## Behavior Changes

Measured over this repo's 6,439 tracked paths and the 63 rules of the shipped pack. The script compared main's
`PathMatcher` selection with `path-in-scope?`. No rule loses a file. These gain files:

1. The 27 rules with no file globs gain the 28 root-level files, such as `deps.edn`, `bb.edn`, `CHANGELOG.md`
   and `.gitignore`. Eight are `:hard-halt` rules the gate judges (003–009, 050). A change to a root-level file
   now costs a judge call for them, and a finding can block. Before, the gate reported them `:passed` on such a
   change, with no check run.
2. `:std/work-spec-authoring` gains 80 specs directly under `work/`. `:std/specification-standards` gains 3 files
   directly under `specs/`. `:std/ui-restraint` gains 7 files directly under a `views/` or dashboard directory.
   All three are `:audit`, so the gate does not judge them.
3. `:std/clojure-no-requiring-resolve` (content scan, `:hard-halt`) and `:std/api-surface-classes` gain
   `build.clj` and `demo-self-implementation.clj`. Neither file calls `requiring-resolve`.
4. Patterns with `?`, braces or classes now match. No rule in the shipped pack uses them.

## Glob Classes in Inline Arrays

The inline-array splitter read a `{` or `}` inside a glob character class as a brace group, and split at a comma
inside one. `glob->regex` reads every character in a class as a literal, so the two disagreed:

1. `excludeGlobs: [a[{]b, vendor/**]` compiled to one item, `a[{]b, vendor/**`, and `vendor/**` excluded nothing.
2. `[a[,]b, c]` split into `a[`, `]b` and `c`.
3. `[src/{x,[}]y,z}/**, c]` closed the group at the `}` in the class and split at the next comma.

The splitter now steps over a class as one run. `policy-pack/glob/char-class` (`span`) decides where a class ends:
an optional `!`, a literal `]` in the first body position, then the next `]`; an unclosed `[` is a literal.
`glob->regex` and the splitter both call it. It is its own namespace because a helper inside `glob` would give that
file a fourth layer. Inside quotes a `[` is text, and `\[` opens no class. A `[` whose closing `]` lies past a later
comma keeps both in one item, as `glob->regex` would read the joined text; quote the first item to split them.

## Testing Plan

1. On the merged tree, run the suites of every touched component and of every caller of a changed function. The
   components are policy-pack, compliance-scanner, semantic-analyzer, gate and governance-provenance. The callers'
   tests are `phase.agent-behavior-test`, the mcp-context-server context-cache tests, and the cli `scan-test` and
   `command-exit-code-test`.
2. `clj-kondo` and stratum lint on every changed Clojure file: clean.
3. New and changed tests:
   1. `glob_test`: each syntax form, and agreement with `PathMatcher` over a pattern × path table outside `**/`.
      It pins the `**/` divergence and tests regex-special characters inside a class (`[a^b]`, `[a&&b]`, `[+-0]`),
      escapes outside a class (`src/file\?.clj`, `{a\,b,c}`, `x\{y\}`), a `}` outside a group (`a}b`, `{a,b}}`)
      and a literal outside the BMP.
   2. `path_scope_test`: `path-in-scope?`, `rule-applies?` and `rule-applies-to-artifact?` agree, and
      `filter-applicable-rules` drops an excluded path.
   3. `mdc_compiler_test`: `excludeGlobs` in list, inline-array and bare-string form, with and without `globs`.
   4. `scan_test`: `scan-repo` over a temp git repo, with and without the exclusion, and a root-level script.
   5. `selection_test` and `changed_files_test`: a root-level file reaches a rule with no file globs. An exclude
      glob keeps a file out, including one in a root-level `fixtures/` directory. `relativize-test`: a nested
      file's relative path is `/`-delimited.
   6. `frontmatter_values_test`: an inline array whose glob class holds `{`, `}`, `,` or a first-position `]`, an
      unclosed `[`, and a `[` inside quotes. `glob_test` covers `char-class/span` directly, and `mdc_compiler_test`
      checks that `excludeGlobs: [a[{]b, vendor/**]` excludes `vendor/x.js`.
4. The behavior-change counts above come from a Babashka script that runs both selections over `git ls-files`.

## Deployment Plan

No configuration or data change. The shipped pack already carries `:exclude-globs` on `:std/bb-over-shell`. The
judge sends more files for rules with no file globs (Behavior Changes item 1). To narrow that, declare file globs
on those rules upstream.

## Related Issues/PRs

1. #2688 shipped `:exclude-globs` and the standards bump this PR builds on.
2. miniforge-ai/miniforge-standards#130 states the zero-or-more reading of `**/` in `meta/rule-format`.
3. The N13 rule-graph delivery delta (§8) requires the gate, the judge and the scanner to share one glob function.
   It records the root-level gap as D10.

## Checklist

- [x] One scope predicate for the gate, delivery, the scanner and the judge
- [x] The matcher implements `?`, braces and classes, and a class never matches `/`
- [x] Selection changes measured rule by rule over this repo
- [x] Suites of touched components and callers green on the merged tree
