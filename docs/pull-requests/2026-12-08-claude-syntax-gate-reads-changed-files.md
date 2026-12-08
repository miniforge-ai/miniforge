<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): the syntax gate reads the files a change leaves

## Overview

The `:syntax` gate parsed only the artifact's `:content` or
`:artifact/content`. The implement phase hands its gates a paths-only
artifact, so the gate parsed an empty string and passed every change. It
now reads every Clojure-family source the change leaves: the `.clj`,
`.cljc`, `.cljs`, `.bb` and `.edn` files `edited-forms/form-file?` names.

1. The artifact's own content: `:content` or `:artifact/content`, and the
   string `:content` of each `:code/files` entry, when its path is a
   Clojure-family file or it has no path.
2. Given a checkout (`:execution/execute-fn` or `:execution/worktree-path`),
   each changed file in it. That is every tracked file that differs from the
   task base, committed or not, plus every untracked file git does not
   ignore. Deleted files are left out. The base is
   `git-change/base-or-head`, which the `:no-secrets` gate now shares: the
   first resolvable of `git-change/base-candidates`, then HEAD. Files are
   read by `git-change/file-text` through `git-change/run`, so a governed
   run reads them inside its capsule. It opens a path only when it is a
   regular file, following links: a link to a FIFO would block the reader
   and a link to a device such as `/dev/zero` would never end.
3. An artifact naming one file under `:artifact/path` is that file alone:
   its own content is read and the checkout is not. A policy rule that uses
   the `:syntax` capability checks each file in its scope as such an
   artifact, so a rule scoped to `src/**` reads only those files, and does
   not re-read the checkout once per file.

Each source is read by `edited-forms/form-spans`, the same reader policy
scoping uses: every syntax enabled, aliases left unresolved, reader
conditionals kept, built-in tagged literals checked. The previous reader,
`clojure.core/read`, refuses `::alias/kw` and `#?(...)`, which the compiler
reads in source files. A reader error names `file:line:column` and gives the
reader's message.

The gate now fails, where it used to pass, in three cases:

- `:file-unreadable`: a changed file it cannot read, including one that is
  not a regular file, and a named Clojure-family file the artifact carries
  no content for.
- `:worktree-uninspectable`: a checkout whose base or changes it cannot list.
- `:nothing-to-check`: an artifact with no content and no checkout.

`form-spans` turned edamame errors and plain `RuntimeException`s into its
`:invalid-input` anomaly. It threw instead on the ex-info tools.reader
raises for a bad string escape or an unknown character name: slingshot
matches an ex-info by its data, so neither catch applied. It now also
catches `[:type :reader-exception]`.

## Motivation

Finding 68: a gate that asserts something about file contents has to read
those contents. Two dogfood runs shipped files the reader refuses past an
implement `:syntax` gate that passed:

- Run 35 (`meta-agent-repair-loop-intervention`, base ffee523), task A:
  `agent/meta/repair_loop_meta_agent.clj` ended with an unclosed form.
  Verify reported it as "Test output could not be parsed", with the
  reader error only inside the output.
- Run 45 (`ariadne-run-identity-threading`, base fb266cc), task 20, round
  5: a docstring read `"True when \ is a tenancy anomaly"`. Verify's
  `:tests-pass` failed with an `invalid-project-list` headline. Policy-verify
  failed with a `:check-error`: `[line 50, col 16] Unsupported escape
  character`, `:type :reader-exception`. That was `form-spans` throwing.
  The round spent the task's fifth and last redirect.

Replayed on those commits in a clone of the dogfood checkout:

| Commit | Gate result |
|--------|-------------|
| run 45 fe1c06c06 | `tenancy/interface.clj:50:16 does not read as Clojure: ... Unsupported escape character` |
| run 45 f6f798c88 (the fix) | passes |
| run 35 68db01655 | `repair_loop_meta_agent.clj:322:1 does not read as Clojure: EOF while reading, expected ) to match ( at [186,1]` |
| run 35 5173c77b2, 476c29055, 7e35f9b4a, b2d9430af | pass |

## Changes in Detail

1. `components/gate/src/ai/miniforge/gate/syntax.clj`: `check-syntax`
   reads artifact content (`artifact-sources`) and checkout files
   (`checkout-sources`). It filters both to Clojure-family paths and reads
   each with `form-spans` (`read-error`). It reports every failure at once,
   deduplicated. It reads no checkout for an artifact with an
   `:artifact/path`. `parse-clojure` is removed; `check-syntax` was its only
   caller.
2. `components/gate/src/ai/miniforge/gate/git_change.clj`: new
   `changed-paths`, the changed paths a checkout still holds:
   `git diff -z --name-only --no-renames --diff-filter=d <base> --` plus
   `git ls-files -z --others --exclude-standard`. It returns nil when git
   cannot list either. New `file-text`: a path's content when it is a
   regular file, following links, else nil, so the gate never opens a
   FIFO or device. Also new: `base-or-head`, `checkout?` and
   `checkout-path`, which `no_secrets.clj` and `policy_pack/scope.clj`
   spelled out inline. Both now call them, so the gates that read a
   checkout agree on whether there is one, where it is, and its base.
3. `components/gate/src/ai/miniforge/gate/edited_forms.clj`: `form-spans`
   also catches `[:type :reader-exception]`. Policy scoping already treats
   the anomaly as a file whose edits cannot be placed, so its findings stay
   errors, not warnings. The policy gate no longer throws on such a file.
4. `components/gate/resources/config/gate/messages/en-US.edn`: messages
   for the four error types, and a `:syntax/description` that says what
   the gate reads.
5. `components/gate/test/ai/miniforge/gate/git_fixtures.clj`: new
   `temp-git-repo`, `head-of` and `capsule-ctx` test fixtures. The
   `no-secrets`, `stale-references`, `stale-references-scope` and
   `stale-references-prose` tests each defined or borrowed their own
   copies; they now share these, and the new syntax and `changed-paths`
   tests use them too. `head-of` keeps the no-secrets test's name, which
   leaves its call sites unchanged.

## Testing Plan

1. New `ai.miniforge.gate.syntax-test`, 5 tests: artifact content and
   `:code/files` content; a broken changed file through a paths-only
   artifact on the host, in a capsule, untracked, and committed after the
   base; unchanged, deleted and non-Clojure files left unread; an
   unreadable changed file, a changed link to a FIFO, a named file without
   content, an unreadable worktree, and no content or checkout.
   `git-change-test` gains `changed-paths`, `file-text`, `base-or-head`,
   `checkout?` and `checkout-path`; `edited-forms-test` gains the escape
   and character-name cases. The FIFO cases run under a deadline, then
   release a blocked reader by opening the FIFO read-write, which does not
   wait for a reader, so a regression fails the test instead of hanging
   it; with `file-text` reverted to a plain `cat`, all three fail.
   `capabilities-test` gains a `:syntax` rule scoped to `src/**`, run
   through `:policy-verify` beside a broken changed `scratch.clj`: a clean
   file in scope passes and a broken one fails. With `syntax.clj` at
   752630fd9, 3 of the 4 assertions this fix adds fail; the fourth, a
   broken in-scope file failing the rule, holds either way. The scoped
   rule there reports `scratch.clj`'s reader error against `src/core.clj`.
2. With main's `syntax.clj` and `edited_forms.clj`, the new syntax and
   edited-forms tests give 17 failures and 2 errors.
3. Mutants, each failing at least one assertion: no Clojure-family filter
   on checkout paths; HEAD as the only base; no failure for an
   uninspectable checkout.
4. Every gate namespace, with main merged in: 301 tests, 1107
   assertions, 0 failures. Every test namespace of workflow,
   phase-software-factory, orchestrator, operator and loop, at d4b4f98ad
   before that merge: 1719 tests, 6513 assertions, 0 failures.
5. The replays in the table above.
6. `clj-kondo --lint` on the thirteen changed Clojure files: 0 errors, 0
   warnings. Stratum lint passes.
7. `form-spans`, called as the gate calls it, reads all 4742 tracked
   Clojure-family files in the repository: a change to any of them that
   leaves it as it reads now passes the gate.

## Deployment Plan

No migration. An implement round that leaves a Clojure-family file the
reader refuses now fails at implement, naming the file.

The implement phase passes its gates the environment's worktree path
(local) or executor (governed). One flow has neither: a local run whose
environment acquisition failed, which `acquire-execution-environment!`
logs and continues. Persistence already refuses to commit that run's work
(`:no-worktree`). Its implement phase now also fails at this gate, with
`:nothing-to-check`.

## Related Issues/PRs

Finding 68 (dogfood run 27). The `:lint` gate's half of that finding (a
stub without policy packs) is separate work. The `:no-secrets` capability
also scans the whole checkout for each file in a rule's scope; it did so on
main before this change, and is separate work too.

## Checklist

- [x] Regression tests fail on the previous code
- [x] A gate that cannot read what it asserts about fails
- [x] Adversarial review and pinned-standards check
