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
   A class containing `/`, or a `-` that starts no range as in `[a-b-c]`, is rejected, so the pattern matches
   nothing, as `PathMatcher` refuses it. Inside a
   class every character is literal: `\`, `&`, `^`, `[` and `]` are escaped. Outside a class, `\` makes the next
   character literal, as in `PathMatcher`, so `src/file\?.clj` matches only `src/file?.clj`. A literal outside the
   BMP, such as an emoji, is quoted as one code point rather than two surrogate halves, so it matches itself. An
   uncompilable pattern, including one ending in `\`, matches nothing instead of throwing, and loading refuses a
   rule that carries one (Malformed Globs below). A `}` outside a brace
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
   separator. A whole-repo scan reads only files Git tracks (Repository Scans Read Only Tracked Files, below).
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
5. A whole-repo scan (`miniforge scan --semantic`) no longer reads untracked or ignored files, files under `.git/`,
   or files inside a submodule. The counts above are over tracked paths, so they do not change.
6. A `.mdc` file whose `globs` or `excludeGlobs` holds a pattern that does not compile no longer compiles, and an
   EDN pack with one fails schema validation. The shipped packs and the pinned standards have none.
7. A pack read without either check is refused where the rule's scope is applied. `compile-pack-checks` returns
   an anomaly, so the gate blocks on the pack. `check-artifact` fails. The scanner skips the rule, and the judge
   reports `:status :error` for it. Before, the pattern matched no path.
8. A scan that refused a rule is incomplete. `miniforge scan` and `miniforge pr review` print each refused rule and
   exit 1, and `pr-review` and `compliance-run!` return an anomaly. The `:compliance-scan` workflow phase fails. A
   standards file that does not compile at scan time is refused the same way, and so is a standards directory that
   does not compile as a whole. Before, each reported only the findings of the rules that ran, and such a directory
   gave a scan of no rules that passed.
9. `compile-standards-pack` returns an anomaly instead of `{:success? false :errors [...]}`: `:invalid-input` for
   a directory that does not compile as a whole, `:not-found` for a missing one. The callers that checked
   `:success?` still read it as a failure.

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

Inside single quotes, `''` is YAML's escaped apostrophe. The splitter closed the quote there, so
`excludeGlobs: ['docs/owner''s-guide, v.md', 'vendor/**']` split the file name at its comma and the exclusion
matched nothing. The splitter now keeps the quote open over `''`, and `strip-quotes` turns `''` into `'` in any
single-quoted value. A quoted item with no closing quote, such as `globs: ['src/**, test/**]`, used to compile
as one glob that kept its quote and matched no path, so the rule ran on nothing. The file now fails to compile,
naming the item, and the scan lists the rule as refused. The pinned standards hold no `''` and no unclosed quote:
they compile to the same rules as before.

## Repository Scans Read Only Tracked Files

Review found that `select-files-for-rule` walked the scan root with `file-seq`. With the `**/*` default gone, a rule
with no file globs selected root-level files Git ignores, such as `.env`, and `judge/analyze-file-in-repo` copies
each selected file into the LLM prompt. Main's `**/*` already reached ignored files one directory down, such as
`sub/.env`, and files under `.git/`.

`select-files-for-rule` now starts from `git ls-files -z`, run in the scan root:

1. Untracked and ignored files are never candidates. Neither are files under `.git/` or inside a submodule; the
   compliance scanner's repo index (`git ls-tree`) does not enter submodules either.
2. A tracked path is read only when it is a regular file reached through no symlink. Git tracks a link, not its
   target, so a tracked link to an ignored `.env`, or a tracked file under a directory later replaced by a link,
   would otherwise carry an untracked file's content. `judge/analyze-file-in-repo` then reads the selected file
   with `compliance-scanner/read-in-repo`, which checks again at read time (Symlinks Are Not Read or Written,
   item 4). A file that is, or sits under, a link put in after selection is not read or sent: it gets a
   `:symlink` judge-failure violation, which blocks the rule like any file the judge did not judge. A file that
   cannot be read for another reason, such as one deleted after selection, gets an `:unreadable` judge failure,
   which blocks the rule the same way.
3. An unmerged path, which `git ls-files` lists once per stage, is selected once.
4. Git runs without the variables that bind it to one repository (`git rev-parse --local-env-vars`), so a git
   hook's `GIT_DIR` or `GIT_INDEX_FILE` cannot point the listing at another index. The listing starts from the
   environment `shell/sh` would pass: `shell/*sh-env*` when a caller binds one, else the process's own.
5. A scan root outside any git work tree, or one that does not exist, selects nothing. The compliance scanner does
   the same there: its repo index is nil and it scans no files. `miniforge scan --semantic` then reports every
   behavioral rule as skipped. "Outside a work tree" means no `.git` entry in the root or any directory above it,
   the entry git's own discovery walks up for. The check reads no git output, so git's message language does not
   matter.
6. Inside a work tree, a failed `git ls-files` is an `:unavailable` anomaly carrying git's exit code and stderr, as
   for a corrupt index or a `safe.directory` refusal. Returning no files there would make an unreadable repo look
   like an empty scan. `analyze-rule` turns the anomaly into `:status :error` with git's message, the shape a rule
   that threw already gets. `miniforge scan --semantic` judges no such rule: its `sort-rule` lists each as refused,
   with git's message and the rule's id. The scan prints `<rule>: refused — git could not list the tracked files in
   …` for each, says it is incomplete, and exits 1, as for any other refused rule. A listing that fails only when
   the judge lists again, after `sort-rule`'s listing worked, ends the same way: `analyze-rule` also returns the
   anomaly under `:anomaly`, and the pass lists it as refused instead of printing an error line. When another rule
   is runnable and judging it throws, as with no LLM client, the pass catches that inside the judging step and
   still returns the rules it could not list, so the scan exits 1. Review found that earlier versions of this PR
   printed an error line per rule and exited 0, first for both cases and then for the second, and then dropped the
   unlisted rules when judging threw.

The changed-files judge, which the workflow gate uses, takes its files from the caller and is unchanged.

## Malformed Globs

A glob that does not compile matches no path. In `excludeGlobs` that scans every file the rule meant to skip, and
nothing reported it. The matcher treats each shape the same in `globs` and `excludeGlobs`:

1. An unclosed group (`vendor/{a,b`), a nested group (`{a,{b,c}}`), a trailing `\`, a class holding `/`
   (`a[b/c]d`), a reversed range (`[z-a]`) and a class `-` that starts no range (`[a-b-c]`, `[a-b-]`, `[--0]`,
   `[^-a]`) do not compile. `PathMatcher` refuses each of them too. A Java regex would read `[a-b-c]` as `a` to `b`,
   `-` and `c`, so as an exclusion it would also skip paths with a `-` there, which its author did not name. A `-`
   first in a class, as in `[-a]` or `[!-a]`, and one just before its end, as in `[a-]`, stay literals, as under
   `PathMatcher`.
2. A class is read by code point, as the regex reads it, so a character outside the Basic Multilingual Plane is
   one character: `[🧪-🧫-]` holds a stray `-` as `[a-b-]` does. `PathMatcher` reads UTF-16 units, so it differs
   from this matcher on such classes in two ways. It accepts `[a-🧫-]`, whose regex also matches `-`; this matcher
   refuses it. It refuses `[🧪-🧫]`, because it compares the second range end's high surrogate with the first
   one's low surrogate; this matcher accepts it and matches the characters it names.
3. An empty alternative compiles and matches the empty string, as under `PathMatcher`: `a{}b` matches `ab`, and
   `config{,.local}.edn` matches `config.edn` and `config.local.edn`. It stays valid. `{,x}` is a real idiom, and
   refusing `{}` alone would be arbitrary.
4. A `}` outside a group is a literal, as before.

`glob/valid?` tells whether a pattern compiles. Loading refuses a rule whose pattern does not, and so does each
caller that applies a rule's scope:

1. The rule schema checks every `:file-globs` and `:exclude-globs` pattern. The error sits at the pattern's index
   and names it: `'vendor/{a,b' is not a valid glob …`. The policy-pack loader validates EDN packs against it.
2. `mdc->rule` fails the file: `frontmatter excludeGlobs has 'vendor/{a,b', which is not a valid glob …`. The pack
   compiles without that rule and lists the failure in its warnings, which `bb standards:pack` prints.
3. Some packs skip both checks. The CLI reads an EDN pack named by `--pack` or `:repo/packs` with
   `edn/read-string`, and an embedder passes `:policy-packs` to the gate as data. So each caller that applies a
   rule's path scope checks the patterns again first. `policy-pack/scope-glob-anomaly` returns an `:invalid-input`
   anomaly naming the rule, the key and the pattern, and the caller refuses the rule on it:
   1. `compile-pack-checks` returns the anomaly for a pack holding such a rule, disabled rules included, since
      resolving packs can enable a rule whose scope came from a disabled one. The gate then blocks with
      `:policy-pack/compile-failed` before any check or judge call.
   2. `check-artifact` fails with one `:policy-pack/invalid-glob` blocking entry and runs no rule.
   3. The judge's `select-files-for-rule` returns the anomaly before listing a file, so `analyze-rule` reports
      `:status :error` with its message. `analyze-rule-on-files` does the same.
   4. The compliance scanner does not run such a content-scan rule and lists the anomaly under the scan result's
      new `:rules-refused` key. This is the path `--pack` and `:repo/packs` reach. The CLI's `--semantic` pass
      reads the compiled standards or the bundled pack, not `--pack`.

   The other callers need no check. `analyze-rules-on-files` serves only the gate's judge, which holds rules from
   packs `compile-pack-checks` accepted. The registry validates a pack against the schema when it registers.
   `agent-behavior` uses scope to pick prompt guidance, from schema-validated user packs and the bundled packs.
   Governance-provenance has no caller outside its tests.
4. The callers of the scanner report each refusal (Refused Rules Make a Scan Incomplete, below).

All 225 globs in the bundled packs, and every glob in the 63 pinned `.mdc` files, compile.

## Refused Rules Make a Scan Incomplete

Review found that a refusal could still end in a clean result. The scanner listed a refused rule under
`:rules-refused`, but `miniforge scan` and `pr-review` read only `:violations`. A `--pack` rule with
`:exclude-globs ["vendor/{a,b"]` ran on nothing, and the scan exited 0. A standards file that does not compile was
left out by `compile-standards-pack` and listed only among the pack's warnings, which `scan-repo` and the CLI's
semantic pass discard. A directory with two files of one name failed as a whole and gave a scan of no rules
that passed. A refused or uncompiled rule now makes the scan incomplete, and each of these callers reports it:

1. `compile-standards-pack` returns `:rules-refused`: one `:invalid-input` anomaly per file that does not compile.
   Its message is the compile error; its data is `{:rule/id :filename}`, with the id the file would define. The
   warnings are unchanged. A directory that does not compile as a whole, such as two files of one name, returns
   an `:invalid-input` anomaly whose message names the directory and the cause, with data
   `{:standards-dir :duplicate-slugs}`. A missing directory returns a `:not-found` anomaly.
   `standards-refusals` reads the refusals from any of these results. A missing directory gives none, since it
   defines no rule: a scan without `--standards`, in a repo that lacks the default `standards/miniforge`, stays
   complete.
2. `scan-repo` adds those to `:rules-refused` when it compiles the standards itself (no `:pack`), beside the
   rules whose globs do not compile. The `:rules` selector cannot exclude them: a file that does not compile has no
   category or detection type, so every such file is listed. A directory that did not compile is one entry.
3. `pr-review` and `compliance-run!` return an `:invalid-input` anomaly carrying the refusals and the scan result
   when `:rules-refused` is not empty. `compliance-run!` then writes no report.
4. `miniforge scan` prints each refused rule with its reason, then
   `Scan incomplete: N refusal(s) above, so the findings do not cover every rule`, and exits 1. A directory that
   did not compile prints its message, which names it, in place of a rule name. It still prints the findings and,
   with `--execute`, applies the fixes it found. The semantic pass returns the refusals of the standards it
   compiles, and keeps them when judging throws (for example, no LLM client). When the standards do not compile
   it still judges the bundled pack, as before. Without `--pack` the policy scan compiles the same files, so
   each refusal is printed once. The lines tell the user which rule did not run, why, and that the count does not
   cover it (UI-030).
5. `miniforge pr review` prints each refused rule and `pr-review failed: Scan incomplete: …`, emits and posts
   nothing, and exits 1, by URL and by path, as `miniforge scan` does. It exited 0 before. `pr.clj` exits 1 on any
   anomaly the review returns, so the rule-source refusals below exit 1 the same way. By path, a repo that does not
   exist, a missing `--base` and a review that throws now return an anomaly too and exit 1; each printed an error
   and exited 0 before. The throw is caught with `try+` on `Object`, so an ex-info is caught as well, and returned
   as a `:fault` with the exception's message. An `--out` format the review cannot emit is refused before the scan
   in every flow; before, it printed an error after the summary and still posted the review. A URL that does not
   parse, a failed checkout or base-ref lookup, and a call with neither a URL nor both `--repo` and `--base`, which
   prints the usage, also exit 1; each exited 0 before. With `--post`, a post that fails, or that has no PR number
   or commit-id, prints its error and exits 1; it exited 0 before. An empty review, which skips the post, still
   exits 0.
6. The `:compliance-scan` workflow phase fails. `enter-compliance-scan` records an `:error` result carrying the
   scan result and `{:message … :data {:rules-refused [...]}}`. `leave-compliance-scan` then marks the phase
   `:failed` with that error, the same state `error-compliance-scan` sets for an exception, and does not count the
   phase completed. The runner sends `:phase/fail` for a `:failed` phase. The phase does not throw: the refusal
   is a result, not an exception (rule 005).
7. `bb standards:pack` (`development/src/compile_standards.clj`) writes the bundled pack only when no rule was
   refused. Otherwise it prints each refused rule with its reason, leaves the pack on disk as it was, and exits
   1. The written pack keeps no `:rules-refused`, so a gate or `--pack` scan reading it could not tell that a
   rule was missing.

An explicit pack is the only rule source. When none of the rules of a `--pack`, or of a pack listed in the repo
config, passed the `:rules` filter, `get-rule-configs` compiled the standards directory in its place and kept
that compile's configs but not its refusals. The scan then ran rules the caller had not chosen, and could not
report the standards rules that failed to compile, since `scan-repo` compiles standards only when no pack is
given. `get-rule-configs` now reads only the pack: with no qualifying rule it returns no configs, and the scan
runs no rule. Without a pack the result is unchanged, since `scan-repo` passes the pack it compiled from the same
standards, and the fallback compiled them again to the same result. `load-pack-detection-configs`, the fallback,
had no other caller and is removed.

The CLI chose the standards directory in two more cases. Packs listed in the repo config whose merged rules were
empty were dropped, and a pack name that matched no file and no bundled pack, given to `--pack` or listed in the
repo config, was skipped; either way the scan ran the standards in their place. `resolve-packs-from-config` now
keeps an empty merged pack, and `resolve-pack` returns a `:not-found` anomaly for an unknown name. `miniforge scan`,
`pr review` and `pr review-monitor` print `Pack <name> is neither a file nor a bundled pack, so none of its rules
can run` and exit 1 before scanning, checking out or listing a PR. A pack file that does not parse already failed
each command. A pack file that parses to something other than a pack, such as nil, false, an empty file, a vector, a
string, or a map whose `:pack/rules` is missing or not sequential, read as no pack before and had the standards
scanned in its place. `resolve-pack` now requires a map with a sequential `:pack/rules`, which may be empty, and
refuses anything else with `Pack <name> is not a map with a :pack/rules list, so none of its rules can run`. `scan`
exits 1 on it, and the review commands refuse it with the unknown name, through `pack-refusal`. Every pack file in
the repo, bundled and fixture, passes the check. A pack with no rules runs no policy rule, and `miniforge scan` says
so after its banner: `Pack <name> has no rules, so the policy scan runs none`, naming the pack's `:pack/id`, the
`--pack` given, or the packs the repo config lists.

The review commands check the pack and a named `--standards` path before any checkout, but `pr review <url>` then
checks out the PR, and the PR can change either: it can replace the pack file with nil or delete the named
directory. `run-pr-review!` now checks both again, against the tree it reviews, with `resolve-pack` and the same
directory check. Its own pack reader is removed: it returned nil for an unknown name, so the standards ran in its
place, and threw on a file that did not parse. A refusal is printed and returned before any scan or post, and `pr
review`, by URL or by path, exits 1 on it. A pack file that does not parse is refused the same way, naming the file.
`pr review-monitor` prints the refusal and posts nothing for that PR, so the next pass reviews it again.

A pack path or repo config that exists but cannot be read, such as a directory or a file without read permission,
made `slurp` throw. `miniforge scan` caught it as `Scan failed`, and the review commands' pack check, which runs
outside any catch, let it out of the command. `read-source` now reads inside a `try+` and returns the
`:anomalies.scan/file-unreadable` anomaly, printed as `<path> could not be read, so none of its rules can run:
<error>`. `scan` exits 1 on it, whether the path is `--pack`, a `:repo/packs` entry or the repo config. `pr review`
and `pr review-monitor` refuse a `--pack` that cannot be read before any checkout or listing.

The stratum check (SL003) blocks any edit to `commands/scan.clj` (6 layers) and `commands/pr_review.clj` (5
layers), so each was split first, in commits with no behavior change. `scan.options` holds pack, repo-config and
selector resolution, `scan.semantic` the semantic pass, and `pr-review.render` the table layout and the posted
summary body. The refusal printing is in `scan.refusals`, which both commands call.

A `--standards` path the user names that does not exist, or is not a directory, is refused: `miniforge scan`
prints `Standards path <path> is not a directory, so none of its rules can run` and exits 1 before scanning. The
user asked for rules that would never run. The scan spec used to set `:default "standards/miniforge"`, so the
command could not tell a named path from none. The spec now only describes the default (`:default-desc`), and
`scan.clj` applies it. With no `--standards`, a missing default stays silent. `miniforge pr review` and
`pr review-monitor` do the same: their specs only describe the default, `run-pr-review!` applies it (it was
`.standards`, which the spec default hid), and a named path that is not a directory prints the same line and
exits 1 before any checkout or PR listing. The stratum check blocked any edit to `pr_review_monitor.clj` (4
layers), so its base-ref lookup moved first to `pr-review-monitor.base-ref`, in a commit with no behavior
change.

## Symlinks Are Not Read or Written

The broadened matcher makes a rule with no file globs cover every path, root-level ones included. A tracked
symlink such as `linked.clj -> ../outside.clj` is listed by `git ls-tree` like any file, so `scan-repo` read its
target, and `--execute` wrote to it. A tracked directory that the working tree replaced with a link had the same
effect for every file under it.

1. `compliance-scanner/symlink` checks each path component below the repo root with `Files/isSymbolicLink`,
   which reads the link and does not follow it. The repo root itself is not checked, since a repo may sit under a
   linked directory such as `/tmp` on macOS. Real paths are not resolved and compared.
2. `scan-repo` does not read a file that a content rule covers when the file, or a directory above it, is a link.
   It lists each under `:files-skipped` as `{:path p :reason :symlink}` and leaves it out of `:files-scanned`.
   `pr-review` carries the list as `:pr-review/files-skipped`. `miniforge scan` and `miniforge pr review` print
   `Not scanned (symlink): <path>` for each. A skipped file does not make the scan incomplete: every rule ran.
3. `patch-file!` refuses the same files. It reads and writes nothing and returns an `:invalid-input` anomaly
   naming the file. `execute!` lists each under `:files-refused`, per rule and in total, and does not stage or
   count it. A rule whose files were all refused makes no commit, push or PR, and is left out of `:prs`, which
   the `:compliance-execute` phase counts as PRs opened. `scan --execute` prints each refused file. Committing and
   opening the PR moved into `commit-and-open-pr!` first, in a commit with no
   behavior change.
4. The scan's read, the patch's read and write, and the semantic judge's read check again when they run, in one
   helper: `symlink/read-in-repo` and `symlink/write-in-repo!`. Each resolves the file's real path and requires
   it to equal the repo root's real path joined with the file's repo path. A link at the file or at any
   directory between the root and it makes the two differ, and the helper returns the `:invalid-input` anomaly,
   with `{:reason :symlink}`, that `patch-file!` returns for a link the first check found. The scan reads it as no
   content, `patch-file!` returns it, and the judge turns it into a `:symlink` failure. The file is then opened
   with `NOFOLLOW_LINKS`, so a final link swapped in after the recheck fails the open and gives the same anomaly.
   JDK 21 and Babashka raise a plain `IOException` there, not a `FileSystemException`, so the catch matches the
   system's ELOOP text (`Too many levels of symbolic links`). Any other I/O error, such as a missing file, becomes
   a `:fault` anomaly (rule 005) instead of a throw: `execute!` lists the file under `:files-refused` and goes on
   with the other files, and the judge gives an `:unreadable` failure. Before this change both threw. No atomic-write
   helper fits this case. `file-durability` publishes through a temporary file and an atomic rename; its
   interface does not expose the rename alone, and a rename would give the patched file a new inode and the
   temporary file's mode. Truncating the existing file with `NOFOLLOW_LINKS` keeps both and refuses a final link
   as the rename would.

## Testing Plan

1. On the merged tree, run the suites of every touched component and of every caller of a changed function. The
   components are policy-pack, compliance-scanner, semantic-analyzer, gate and governance-provenance. The callers'
   tests are `phase.agent-behavior-test`, the mcp-context-server context-cache tests, and the cli `scan-test` and
   `command-exit-code-test`. The scope-time refusal adds phase-deployment's `deploy-authority-test` and
   workflow-compliance-scanner's `phases-test`, callers of `check-artifact` and the scanner.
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
   7. `selection_test` (`select-files-for-rule-tracked-only-test`) runs in a temp git repo isolated from the host:
      no inherited `GIT_*` variables, no system or global config, no init template, and
      `core.excludesFile=/dev/null`. A rule with no file globs, and a rule whose globs match every planted file,
      both select only the tracked `src/core.clj`. Not selected: an untracked file, an ignored `.env` at the root
      and in a subdirectory, a tracked link to the `.env`, and a tracked file under a directory replaced by a link
      to an ignored directory. An unmerged path is selected once. A directory outside any work tree, and a missing
      one, select nothing. `core_test`'s temp repo now tracks its source file.
   8. `selection_test` (`select-files-for-rule-listing-failure-test`): a repo whose `.git/index` is truncated yields
      an `:unavailable` anomaly carrying git's exit code and stderr, and a missing scan root inside a work tree
      selects nothing. `core_test`: `analyze-rule` on that repo returns `:status :error` with git's message and
      makes no judge call. The cli `scan-test`: `run-semantic-analysis` on that repo prints an error for the rule
      and no "Skipped" line. A `safe.directory` refusal, forced with git's own test switch
      `GIT_TEST_ASSUME_DIFFERENT_OWNER=1` bound through `shell/with-sh-env`, yields the same anomaly with exit 128.
   9. `selection_test` (`select-files-for-rule-inherited-git-env-test`): with `GIT_DIR`, `GIT_WORK_TREE` or
      `GIT_INDEX_FILE` pointing at another repository in the environment `sh` inherits, a scan of the `pkg/`
      subdirectory still selects only its own tracked file. Each variable alone changes what git lists there:
      another index's paths, an untracked file of the scan root, or the whole index without the `pkg/` prefix.
   10. `glob_test` (`malformed-pattern-test`): each malformed shape is not `valid?`, matches nothing, and
       `PathMatcher` refuses it; the empty alternatives are valid and match as under `PathMatcher`. `schema_test`:
       a bad pattern under either key fails `RuleApplicability`, the error at its index names it, and the valid
       pattern beside it has none. `mdc_compiler_test`: an unclosed and a nested group in `excludeGlobs`, and an
       unclosed group in `globs`, fail the file and name the key and pattern. In a pack the bad file counts as
       failed, its warning names the pattern, and the good file compiles.
   11. `scope_refusal_test`, on a pack read with `edn/read-string`: `scope-glob-anomaly` names the rule, key and
       pattern under either key and passes valid globs; `compile-pack-checks` refuses the pack, the rule disabled
       or not; `check-artifact` blocks with one entry and finds nothing on the excluded file. `core_test`
       (`analyze-rule-invalid-exclude-glob-test`): such a pack, read as the CLI's `safe-read-edn` reads it, over
       a temp repo tracking `src/core.clj` and `vendor/a/x.clj`, gives `:status :error` naming `vendor/{a,b`,
       and no prompt reaches the judge. `changed_files_test`: `analyze-rule-on-files` the same. `scan_test`:
       the scanner runs the rule on no file and `:rules-refused` names it. The gate's `policy_pack_test`: an
       acting semantic rule with such an exclusion blocks with `:policy-pack/compile-failed` naming the pattern,
       and the judge never runs.
   12. Refused rules. `mdc_compiler_test`: a pack's `:rules-refused` names `:std/bad`, `bad.mdc` and the compile
       error, and is empty for a clean pack. The compliance-scanner `scan_test`
       (`scan-repo-refuses-a-standards-file-that-does-not-compile`) compiles a standards directory at scan time and
       finds the same refusal. `pr_review_test`: `pr-review` and `compliance-run!` return the anomaly for a scan
       that refused a rule, with no comments and no report written. The cli `scan-test`: `scan-cmd` with a
       `--pack` rule whose exclusion is `vendor/{a,b` exits 1 and prints the rule, its reason and the incomplete
       line. With a standards file that does not compile it does the same, prints the rule once with
       `--semantic`, and the semantic pass alone reports it under `--pack`. A refusal with no rule id prints as
       `unknown`. The cli `pr-review-test`: `run-pr-review!` prints the refusal and the failure, no summary, and
       posts nothing.
   13. A standards directory that does not compile. `mdc_compiler_test`: two files named `duplicate.mdc` give the
       `:invalid-input` anomaly naming the directory and the name, and `standards-refusals` returns it. A missing
       directory gives a `:not-found` anomaly and no refusal. The compliance-scanner `scan_test`
       (`scan-repo-refuses-a-standards-directory-that-does-not-compile`) and `pr_review_test`
       (`standards-directory-that-does-not-compile-fails-review-and-run`) run real scans of such a directory:
       `scan-repo` lists it, and `pr-review` and `compliance-run!` return the anomaly and write nothing. The cli
       `scan-test`: `scan-cmd` exits 1 and prints the directory line and the incomplete line, once with
       `--semantic`, and from the semantic pass alone under `--pack`. The semantic pass keeps a file's refusal
       when the LLM client cannot be created, and `scan-cmd` with `--pack --semantic` then still prints it and exits 1.
       The workflow-compliance-scanner `scan-refusal-test` (a new
       namespace, since `phases-test` measures 4 layers): a refused rule fails the phase with the refusals in
       `[:phase :error :data]` and no completed count; the same scan without it completes.
4. The behavior-change counts above come from a Babashka script that runs both selections over `git ls-files`.
5. Mutants of the tracked-file restriction, each loaded over `selection` in one JVM and run against
   `selection_test`; the source file was never edited, and its SHA-256 matched before and after:
   1. `file-seq` restored as the candidate source: killed (4 failures; it selected `.env`, `sub/.env`,
      `.git/config` and the untracked file, and outside a work tree it selected `src/core.clj`).
   2. `git ls-files --cached --others`, the tracked filter dropped: killed.
   3. `--cached --others --exclude-standard`, untracked but not ignored files added: killed (`scratch.clj`).
   4. The no-symlink check dropped: killed (`linked.edn`, `conf/app.edn`).
   5. Only the final path component checked for a link: killed (`conf/app.edn`).
   6. `distinct` dropped: killed (the unmerged path three times).
   7. The directory guard dropped: killed (git cannot start in a missing directory).
   8. The inherited environment kept, repository variables included: survived in this round, which had no test
      seam. Item 7 kills it.
6. Mutants of the listing-failure handling, loaded the same way and run against `selection_test`, the two
   listing-failure and parallel tests in `core_test`, and the cli semantic test; both source files' SHA-256
   matched before and after:
   1. `[]` on any listing failure, as before: killed in all three suites (the anomaly checks fail, `analyze-rule`
      reports `:completed`, and the cli prints "Skipped" with no error).
   2. The work-tree check dropped: killed (a directory outside any repo becomes an anomaly).
   3. `analyze-rule` ignoring the anomaly: killed (it judges the anomaly map's entries and throws).
   4. `select-files-for-rule` filtering the anomaly instead of returning it: killed.
   5. The directory guard dropped: killed (git cannot start in a missing directory inside a work tree).
7. Mutants of the environment strip, loaded the same way and run against `selection_test`; the source file's
   SHA-256 matched before and after:
   1. No strip, the inherited environment passed whole: killed (all three variables).
   2. `GIT_DIR`, `GIT_WORK_TREE` or `GIT_INDEX_FILE` dropped from the list, each as its own mutant: each killed.
   3. `shell/*sh-env*` ignored, the process environment used: killed by the `safe.directory` test.
8. Mutants of the glob refusal, loaded the same way and run against `glob_test`, `schema_test`, `mdc_compiler_test`
   and `selection_test`; all four source files' SHA-256 matched before and after:
   1. The schema back to `[:vector string?]` for both keys: killed.
   2. `mdc->rule` checking no glob: killed.
   3. `mdc->rule` checking only `globs`, or only `excludeGlobs`, each as its own mutant: each killed.
   4. `valid?` accepting every string: killed.
9. Mutants of the scope-time refusal, loaded the same way and run against `scope_refusal_test`, `core_test`,
   `changed_files_test`, `selection_test`, `scan_test` and the gate's `policy_pack_test`. After each policy-pack
   mutant the policy-pack interface was reloaded, since it holds the functions by value. All six source files'
   SHA-256 matched before and after:
   1. `select-files-for-rule` without the check: killed (`analyze-rule` sent `vendor/a/x.clj` and
      `src/core.clj` to the judge).
   2. `analyze-rule-on-files` without the check: killed.
   3. The scanner without the check: killed (it flagged the files the exclusion names).
   4. `compile-pack-checks` without the check: killed (the gate ran the judge).
   5. `compile-pack-checks` checking only enabled rules: killed.
   6. `check-artifact` without the check: killed.
   7. `scope-glob-anomaly` checking only `:file-globs`: killed.
10. Mutants of the refusal reporting, loaded the same way in one JVM and run against `mdc_compiler_test`, the
    compliance-scanner `scan_test` and `pr_review_test`, and the cli `scan-test` and `pr-review-test`. After the
    policy-pack mutant its interface was reloaded. All seven source files' SHA-256 matched before and after. Each
    mutant was killed:
    1. `compile-standards-pack` listing no refusal.
    2. `scan-repo` dropping the compile refusals.
    3. `pr-review` without the incomplete-scan check.
    4. `compliance-run!` without it.
    5. `run-scan` reporting no refusal.
    6. `scan-cmd` not exiting on the refusal anomaly.
    7. The semantic pass dropping the compile refusals.
    8. `report-incomplete-scan!` without `distinct-refusals`: the rule printed twice.
    9. `run-pr-review!` without the anomaly check.
11. Mutants of the directory refusal and the phase, loaded the same way in one JVM and run against
    `mdc_compiler_test`, the compliance-scanner `scan_test` and `pr_review_test`, the cli `scan-test` and the
    workflow-compliance-scanner `scan-refusal-test`. All five source files' SHA-256 matched before and after. Each
    mutant was killed:
    1. `standards-refusals` returning no refusal for a directory that did not compile.
    2. `compile-standards-pack` returning the old failure map for two files of one name.
    3. `scan-repo` reading only `:rules-refused` from the compile result.
    4. The semantic pass reading only `:rules-refused`.
    5. The semantic pass dropping its refusals when judging throws, the refusals of rules git could not list among
       them (by trace: without the judging step's catch, the outer catch returns only the standards' refusals).
    6. The directory refusal printed as an unknown rule.
    7. `enter-compliance-scan` ignoring the refusals.
    8. `leave-compliance-scan` not failing the phase.
    9. `leave-compliance-scan` counting the failed phase as completed.
12. The pinned standards (63 files) compile with no refusal, and a missing `.standards` gives none, so a default
    scan does not start failing.
13. The policy-pack, compliance-scanner and semantic-analyzer suites with the cli `scan-test`: 493 tests, 5159
    assertions, all passing. The gate, governance-provenance, `phase.agent-behavior-test`, phase-deployment
    `deploy-authority-test`, workflow-compliance-scanner `phases-test` and cli `command-exit-code-test` suites:
    391 tests, 1611 assertions, all passing. Every bundled pack passes `compile-pack-checks`.
14. After the refusal reporting and the directory refusal: the policy-pack, compliance-scanner and
    workflow-compliance-scanner suites with the cli `scan-test`, `command-exit-code-test`, `main-exit-code-test`,
    `pr-review-test` and `pr-list-test`: 512 tests, 5206 assertions, all passing.
15. `symlink_test` builds a git repo with a regular file, a committed `linked.clj -> ../outside.clj`, and a
    committed `sub/inner.clj` whose directory the working tree replaces with a link to a directory outside the
    repo. Each file holds a violation. `scan-repo` and `pr-review` report only the regular file's and list both
    linked files as skipped. `execute!` patches the regular file, refuses both linked files, and leaves both
    outside files byte-identical. A plan holding only one linked file makes no git or gh call and lists no PR.
16. The cli `scan-test` checks that a named `--standards` path that is missing, or is a file, exits 1 with one
    line naming it and no scan; that a scan with no `--standards` does not exit; that skipped and refused files are
    printed; and that the scan spec sets no `--standards` default. The cli `pr-review-test` checks the skipped
    line.
17. Mutants of the symlink handling and the `--standards` check, loaded the same way in one JVM and run against
    `symlink_test`, the cli `scan-test` and the cli `pr-review-test`. All eight source files' SHA-256 matched
    before and after. Each mutant was killed:
    1. `scan-repo` without the symlink check.
    2. `scan-repo` listing the skipped files but scanning them anyway.
    3. `patch-file!` without the symlink check. The directory case fails on the outside file's bytes; the
       root-level link fails the `NOFOLLOW_LINKS` open.
    4. `execute!` counting a refused file as patched.
    5. A rule with every file refused still committing and opening a PR.
    6. `execute!` dropping `:files-refused`.
    7. `execute!` listing a rule that opened no PR under `:prs`.
    8. `pr-review` dropping the skipped files.
    9. `scan` without the `--standards` check.
    10. `scan-cmd` printing the `--standards` refusal a second time as a parse error.
    11. `scan` not printing skipped files; `scan --execute` not printing refused files; `pr review` not printing
        skipped files, each as its own mutant.
    12. The scan spec given back its `--standards` default.
18. After the symlink handling and the `--standards` check: the suites of item 14 with `symlink_test` and the cli
    `parse-errors-test`: 525 tests, 5281 assertions, all passing.
19. `compile_standards_test` runs `-main` over a temporary standards directory. With one good file it writes the
    pack. With a file whose `excludeGlobs` does not compile, it prints the refused rule, leaves the earlier pack
    unchanged and exits 1. `frontmatter_values_test` checks `'owner''s-guide, v.md'` as one item, a plain
    single-quoted item, a double-quoted item holding a comma, a single-quoted scalar with `''`, and three unclosed
    quotes, each refused naming the item; through `mdc->rule`, the `''` exclusion and the refused file.
    `symlink_test` puts a link in place of a file after the check, before the read and between the read and the
    write: each gives the link anomaly and leaves the outside file unchanged; a missing file still throws. The
    cli `pr-review-test` checks that neither spec sets a `--standards` default, that `run-pr-review!` defaults
    to `standards/miniforge`, and that `pr review` (by path and by URL) and `pr review-monitor` exit 1 on a
    named missing path before any checkout, review or PR listing, and do not exit without one.
20. Mutants of this round, loaded the same way in one JVM and run against those four test namespaces. All seven
    source files' SHA-256 matched before and after. Each mutant was killed:
    1. `-main` writing the pack when a rule was refused.
    2. `split-array-items` closing the quote at `''`.
    3. `strip-quotes` keeping `''`.
    4. `parse-inline-array` keeping an unclosed item.
    5. `patch-file!` letting the final-link error through.
    6. `patch-file!` turning any I/O error into a link refusal.
    7. `pr review` without the `--standards` check; `pr review-monitor` without it, each as its own mutant.
    8. Each spec given back its `--standards` default, as two mutants.
    9. `run-pr-review!` defaulting to `.standards` again.
21. The pinned standards compile to the same 63 rules with the old and new frontmatter parser, with no refusal,
    and `-main` over them writes the pack without exiting.
22. After this round: the suites of item 18 with `compile_standards_test`: 532 tests, 5327 assertions, all passing.
23. `judge_test` selects a repo's tracked `build.clj`, judges it once, then replaces it with a link to the ignored
    `.env`. The second call returns one `:symlink` judge failure for `build.clj` and does not call the judge, so no
    request carries the secret; a missing file gives an `:unreadable` judge failure. A second test selects
    `sub/build.clj` and replaces `sub` with a link to a directory outside the repo before the read; the judge is not
    called. Two mutants, loaded the same way and run against `judge_test`, `parsing_test` and `core_test`, were
    killed: reading the file with `slurp` again, and taking any I/O error for a link. The judge's source SHA-256
    matched before and after. The semantic-analyzer suites with the cli `scan-test`: 48 tests, 279 assertions, all
    passing. With the real-path recheck and its anomaly returns, the compliance-scanner,
    workflow-compliance-scanner, semantic-analyzer and cli `scan-test` suites ran 199 tests, 785 assertions, all
    passing. Six mutants are killed: dropping the recheck from `read-in-repo`, dropping it from `write-in-repo!`,
    taking any I/O error for a link, rethrowing a non-link I/O error, the judge reading the file directly, and the
    judge calling every read anomaly a link.
24. `scan-test` builds a Git repo that is also its standards directory, with one content rule that flags
    `notes.txt`. Scanned from the directory, the rule flags the file; with an explicit pack that lacks the rule, the
    scan has no violations and no rules scanned. A mutant that compiles the standards when the pack yields no
    config, loaded the same way, was killed. After this change the same suites ran 200 tests, 787 assertions, all
    passing.
25. The cli `scan-test` checks that repo-config packs with no rules are kept, that an unknown pack is the
    `:not-found` anomaly whether named by `--pack` or the repo config, and that `scan --pack` with an unknown name
    exits 1 with one message and no scan. `pr-review-test` checks that `pr review`, by path and by URL, and `pr
    review-monitor` exit 1 on an unknown pack before any checkout, review or listing, and that a bundled pack is not
    refused. Five mutants were killed: dropping an empty pack, returning nil for an unknown name, `scan` printing
    nothing for it, and each review command ignoring it. A `scan-cmd` test lists a pack with no rules in the repo
    config and points `--standards` at a directory whose `bad.mdc` would be refused: the scan exits 0, names the
    empty pack, and never mentions `bad.mdc`. Restoring the drop of an empty pack, and removing the message, are
    each killed. A pack file holding nil, false, nothing, a vector, a string, `{}` or a map of rules is refused by
    `resolve-pack` and through the repo config; `scan --pack` and `pr review --pack` with a file holding nil exit 1
    before any scan or review. Mutants that accept any value, accept any map, print the refusal as an EDN parse
    error, or let the review check ignore it are each killed. The cli suites (`scan-test`, the exit-code, pr review,
    pr list, parse-error, execution-mode and policy tests): 56 tests, 316 assertions, all passing.
26. `pr-review-test` calls `run-pr-review!` with a pack file holding nil, a pack file that does not parse, and a
    named standards path that does not exist: each is printed and returned as the refusal, with the file named for
    the parse error, and none is scanned. A usable pack is scanned. `pr review` by path with a pack file that does
    not parse exits 1 with no scan. By URL, with a pack file that is valid at the first check and holds nil after
    the stubbed checkout, it exits 1 with no scan. Seven mutants were killed: the review without its check, without
    the standards half, and without the pack half; each flow ignoring the review's refusal; a parse error not
    counted as a refusal; and a parse error printed without its file. The cli suites of item 25 with `main-test`,
    `pr-monitor-test` and `typed-defaults-test`: 86 tests, 433 assertions, all passing.
27. In `scan-test`, a directory given as a pack, by name or as a `:repo/packs` entry, is the `:file-unreadable`
    anomaly. With a directory as `--pack`, as a `:repo/packs` entry, or in place of the repo config, `scan` exits 1
    naming the path and runs no scan; for `--pack` and the repo config the test also checks that no `Scan failed` is
    printed. `pr-review-test` checks that a review whose scan refused a rule exits 1 and posts nothing, by path and
    by URL, that a passing review exits 0 in both flows, and that a directory given as `--pack` is refused before
    any review. Six mutants were killed: each flow exiting 1 only on a rule-source refusal, as before; the pack path
    and the repo config each read outside `read-source`; the review pre-check letting an unreadable pack through;
    and an IO failure reported as a parse error. The same cli suites: 88 tests, 449 assertions, all passing.
28. `pr-review-test` makes the by-path review throw an ex-info and an `IllegalStateException`: each is printed as
    `pr-review failed: <message>`, returned as a `:fault` with that message, and exits 1. A repo path that does not
    exist, a blank `--base`, and `--out yaml` each print their error, return an anomaly, exit 1, and scan nothing.
    Four mutants were killed: the catch returning nil, the catch selecting `Exception` (which misses an ex-info
    under `try+`), a by-path refusal returning nil, and an unknown `--out` not refused. The same cli suites: 89
    tests, 467 assertions, all passing.
29. `pr-review-test` runs `pr review` with `--repo` and no `--base`, and with no arguments: each prints the usage
    and exits 1. By URL, a URL that does not parse, a failed checkout, and a failed base-ref lookup each print their
    error and exit 1 without a review; a URL whose checkout and base ref resolve runs the review and exits 0. Four
    mutants, each dropping one of those exits, were killed. The same cli suites: 90 tests, 483 assertions, all
    passing.
30. `pr-review-test` runs `pr review --post` by path with one comment to post: a post that fails prints `pr-review
    post failed: [:gh-failed] …` and exits 1, a post with no PR number or a blank commit-id exits 1, and a post that
    succeeds exits 0. Three mutants were killed: the post failures returning nil, the review ignoring the post's
    outcome, and the scan's anomaly not returned. The same cli suites: 91 tests, 488 assertions, all passing.
31. `glob_test`: `[a-b-c]`, `[a-b-]`, `x[a-c-e]y`, `[--0]` and `[^-a]` are not `valid?`, match nothing, and
    `PathMatcher` refuses each; `[-a]`, `[a-]`, `[!a-]`, `[a-cx-z]` and `[^a-c]` match as under `PathMatcher` over
    the path table. Two mutants, loaded in place of `char-class/stray-hyphen?` with the glob namespace reloaded,
    were killed: one that finds no stray `-`, and one where a leading `^` starts a range. `glob_test`: 4 tests,
    1854 assertions, all passing.
32. `glob_test`: `[🧪-🧫-]` is not `valid?`, matches nothing, and `PathMatcher` refuses it. `[a-🧫-]` is not
    `valid?`, though `PathMatcher` accepts it and matches `-`. `[a-🧫]`, `[🧫-]` and `[!🧫]` are valid and match
    as under `PathMatcher`. Two more mutants were killed: one that steps the body by UTF-16 unit, and one that
    steps only a range's end by unit. `glob_test`: 4 tests, 1871 assertions, all passing.

## Deployment Plan

No configuration or data change. The shipped pack already carries `:exclude-globs` on `:std/bb-over-shell`. The
judge sends more files for rules with no file globs (Behavior Changes item 1). To narrow that, declare file globs
on those rules upstream.

## Known Limits

1. The real-path recheck and the open are two steps. A directory above the file swapped for a link between them
   is still followed: the JVM has no `openat`, so a path cannot be opened relative to a directory already
   checked. `NOFOLLOW_LINKS` covers only the final component. The window is the time between two system calls in
   one thread. A pull request cannot use it, since a committed link is caught at selection, and a process that
   can swap directories in the working tree as the same user can read the files itself.
2. The recheck compares paths exactly. On a case-insensitive filesystem, such as the macOS default, a file whose
   name on disk differs in case from the path Git lists, for example after a case-only rename, gives a different
   real path and is treated as a link. It is refused, not read through.

## Follow-ups

1. Locale of the refusal messages (rule 050). The compile refusals' text lives in policy-pack's `system.edn`, its
   only catalog, and reaches `miniforge scan` output as is. It is not in the CLI's locale catalog.
2. Other readers that meet a tracked link. repo-index counts the lines of a link's target. The semantic pass and
   the exceptions-as-data linter already leave linked files out, but do not list them as skipped. The scan's own
   read of a link swapped in after the check, at the file or at a directory above it, gives that file no findings
   and does not list it as skipped.
3. A `:rules` selector that matches no rule in the rule source runs no rule and reports no findings. The result's
   `:rules-scanned` is empty, but no caller reads it, so the scan passes.
4. Where a review reads its rules from. `pr review-monitor` resolves a relative `--pack`, a relative `--standards`
   and the default `standards/miniforge` against the process directory, the operator's checkout, both when it
   validates and when it scans, so the PR under review cannot change the rules that review it. The URL flow
   of `pr review` checks the PR out into that same tree first, so there the PR's own copy of the rules is
   read: a PR can weaken the rules it is reviewed by. Both behaviours predate this PR. The follow-up is to
   read rule sources from the base ref, or a fixed operator path, in every flow.
5. A semantic rule whose judge call throws or times out. `scan --semantic` prints `<rule>: error — …` or a
   timeout line for it and goes on, so the scan can exit 0 with that rule unjudged. This predates the PR, which
   changes only rules whose files could not be listed. Counting a judge failure as a refusal would make one
   slow or failed LLM call fail the whole scan, while a scan with no LLM client at all still exits 0 after
   printing that semantic analysis is unavailable; the two should be decided together.

## Related Issues/PRs

1. #2688 shipped `:exclude-globs` and the standards bump this PR builds on.
2. miniforge-ai/miniforge-standards#130 states the zero-or-more reading of `**/` in `meta/rule-format`.
3. The N13 rule-graph delivery delta (§8) requires the gate, the judge and the scanner to share one glob function.
   It records the root-level gap as D10.

## Checklist

- [x] One scope predicate for the gate, delivery, the scanner and the judge
- [x] The matcher implements `?`, braces and classes, and a class never matches `/`
- [x] Selection changes measured rule by rule over this repo
- [x] Whole-repo scans read only files Git tracks
- [x] A tracked-file listing that fails inside a work tree is reported, not taken for an empty scan
- [x] A rule glob that does not compile is refused at load and where a rule's scope is applied, naming the pattern
- [x] A refused or uncompiled rule makes a scan incomplete, and the scan and review callers report it
- [x] A standards directory that does not compile is refused, and the `:compliance-scan` phase fails on any refusal
- [x] A named `--standards` path that is not a directory is refused by `scan`, `pr review` and
      `pr review-monitor`
- [x] `bb standards:pack` writes no pack while a rule is refused
- [x] A single-quoted inline-array item reads `''` as one apostrophe; an unclosed quote fails the file
- [x] A file reached through a symlink is neither scanned nor patched, and each is listed
- [x] An explicit pack is the only rule source; standards are not scanned in its place
- [x] A pack that cannot be found, or is not a pack, is refused by `scan`, `pr review` and `pr review-monitor`
- [x] A pack with no rules is kept as the rule source, and `scan` says it has no rules
- [x] `pr review` checks its pack and a named `--standards` path again after checking out the PR
- [x] `pr review` exits 1 when its scan refused a rule, and posts nothing
- [x] Every failure of `pr review` by path, including a review that throws, returns an anomaly and exits 1
- [x] `pr review` exits 1 when it cannot start a review: bad URL, failed checkout or base ref, or usage
- [x] `pr review --post` exits 1 when the review cannot be posted
- [x] A pack or repo config that cannot be read, such as a directory, is refused as data, not thrown
- [x] Suites of touched components and callers green on the merged tree
