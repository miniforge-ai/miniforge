<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(lint): the :lint gate runs stratum-lint on changed Clojure files

## Overview

Agent commits skip `.githooks`, so stratum-lint never saw them, and an
over-budget namespace (SL003) reached verify and review. This PR adds
`bb lint:stratum-files`, which runs stratum-lint `--fix` and then the
check over the files it is given, and declares it in
`.miniforge/config.edn` so the implement phase's `:lint` gate runs it on
every changed `.clj` and `.cljc` file.

The task code comes from dogfood run 53, which implemented
`work/lint-stratum-declaration.spec.edn`. Both of its tasks passed review
and stopped at release (finding 23). This PR ports task A's `bb.edn`,
`tasks/stratum.clj` and test onto current main, with the fixes listed
below. Task B's config change used the `:repo-lint/linters` key, which
was replaced in #2793, so the declaration is written fresh in the current
`:lint/linters` form.

## Motivation

Finding 56 from the Linux dogfood loop: in run 15 a 4-layer
`privacy_filter.clj` passed the implement gates and four verify rounds,
and the reviewer caught it after a 10.8-minute review, at the cost of a
redirect. Runs 21, 24, 25 and 61 also produced stratum findings that no
gate saw.

## Changes in Detail

1. `bb.edn`: new `lint:stratum-files` task (calls
   `stratum/lint-files!`) and `test:stratum-lint-files` task.
2. `tasks/stratum.clj`:
   - New `lint-files!`: with no files it exits 0 without running
     stratum-lint; otherwise it runs `--fix`, then the plain check. Exit 0
     when the files are clean or fully fixed, 1 when findings remain or
     `--fix` cannot resolve a file (a parse failure, SL000), 2 on any
     other nonzero stratum-lint exit. The Clojure CLI also exits 1 when it
     cannot build the classpath, so a 1 is a finding only when the output
     says so. It never stages or commits.
   - Every stratum-lint call (the hook's `--fix`, its two plain checks,
     and the new task) goes through one subprocess helper,
     `stratum-lint-subprocess`. The SHA-pinned coordinate moves from the
     `stratum-lint-deps` value into that helper, so the namespace stays
     at three layers (run 53's version had four, which its task commits
     never showed because they skip the hook).
3. `.miniforge/config.edn`: `{:id :stratum-lint :extensions ["clj"
   "cljc"] :command ["bb" "lint:stratum-files"] :timeout-ms 180000}`
   before the `:clj-kondo` entry, with a comment on what it does and what
   it needs. The gate runs the linters in declared order and keeps every
   failure. `--fix` regroups definitions under Layer headings, so
   clj-kondo runs second and checks the source the phase persists. Run
   before `--fix`, clj-kondo could deny on an unresolved same-file callee
   that `--fix` then reorders away.
4. New `tasks/stratum_lint_files_test.clj`: five subprocess tests (no
   arguments, clean file, 4-layer file exits 1 with SL003, unparseable
   file exits 1 with SL000, fixable file exits 0 and is rewritten).
5. `work/lint-stratum-declaration.spec.edn` moves to `work/done/`, with
   its step 2 changed from after the `:clj-kondo` entry to before it, and
   its step 1 exit contract changed to say a Clojure CLI failure exits 1.
6. `projects/miniforge/test/ai/miniforge/gate/lint_integration_test.clj`:
   its worktree of this repository now commits the declaration cut to its
   `:clj-kondo` entry before each test (`clj-kondo-only`). These tests are
   about clj-kondo and run in CI's project integration step, where the
   private stratum-lint repository cannot be fetched. With the full
   declaration, stratum-lint's denial would join each result there.

Fixes to the run 53 code:

1. Its namespace docstring claimed a "project-wide policy" exempting
   `tasks/` from the message-catalog rule and told reviewers not to flag
   it. No such policy exists (finding 97, prompts fixed in #2767). The
   paragraph is gone.
2. It mapped every nonzero `--fix` exit to 2, so a file that does not
   parse read as a tool failure. Exit 1 now stays 1; the new SL000 test
   pins this.
3. Its plain-check step dropped stratum-lint's output on an unexpected
   exit. It now prints the output on any exit.
4. The test docstrings said the tests were tagged as integration tests
   and that a timeout lives in `config.edn`. Neither was true. They now
   say how the tests run and why CI does not run them.
5. The `bb.edn` doc string named the `:repo-lint` gate; it is `:lint`.

## Behaviour changes

1. Every implement attempt that changes a `.clj` or `.cljc` file now runs
   stratum-lint `--fix` on those files. The fixes (`^{:stratum N}`
   metadata, definitions regrouped under regenerated layer headings) stay
   in the worktree, and the phase's persistence commit picks them up.
   Verify runs the `:lint` gate too, after its tests. In every workflow
   shipped today, implement's gates include `:lint`, so verify's `--fix`
   finds nothing left to change. A workflow whose implement gates omit
   `:lint` would get verify's rewrites persisted after its tests ran.
2. A changed file that is still over the layer budget after `--fix`
   denies the attempt with the SL003 line in the implementer's prompt.
   This includes files that were over budget before the task: 234 Clojure
   files on main report SL003 today. A task that edits one of them must
   split it, as the pre-commit hook already requires of a human commit.
3. The gate needs stratum-lint where the checkout is. The pinned
   repository is private, so the host (local mode) or the capsule
   (governed mode) needs GitHub access or a cached copy in `~/.gitlibs`.
   Without either, the linter cannot start and the gate denies every
   Clojure change. The denial reports exit 1, as findings do, with the
   failed clone in its output. CI's project integration step showed this
   on this PR's second commit.
4. Pre-commit hook: a `--fix` exit other than 0 or 1 now exits 2 instead
   of stratum-lint's own code. Git aborts the commit on any nonzero exit,
   so the outcome is unchanged.

Not changed: `tasks/stratum.clj` prints raw English prose, which rule 050
(localization) does not allow, and no bb task has a message catalog to
route it through (as `2026-12-04-fix-llm-probe-tls-trust.md` also notes).
This PR moves the existing `--fix` failure line into `run-fix-step!` and
adds no prose of its own. A catalog for bb tasks is separate work.

## Testing Plan

1. `bb test:stratum-lint-files`: 5 tests, 9 assertions, 0 failures. With
   exit 1 mapped back to 2, the SL003 and SL000 tests fail.
2. clj-kondo and stratum-lint clean on `tasks/stratum.clj` and the test
   file; `bb check:bb-classpaths` passes.
3. The pre-commit hook's stratum-lint ran through the shared helper on
   this PR's own commits.
4. `ai.miniforge.gate.lint-integration-test` (`-M:test:integration` in
   `projects/miniforge`): 4 tests, 11 assertions, 0 failures.

## Deployment Plan

None. Runs on a base that includes this commit read the new
`.miniforge/config.edn`. The spec's last acceptance criterion, a dogfood
run redirected from implement on SL003, can be checked only after merge.

## Related Issues/PRs

1. Findings 56 and 97 from the Linux dogfood loop.
2. #2793 added the `:lint` gate; #2805 added `:lint/required?`.
3. #2767 made prompts require a source for any exemption claim.

## Checklist

- [x] Gate code unchanged; declaration data and a bb task only
- [x] One stratum-lint SHA pin, shared with the pre-commit hook
- [x] The task never stages or commits
- [x] Behaviour changes listed above
