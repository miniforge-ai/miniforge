<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): `:lint` runs the linters a repository declares

## Overview

The implement phase's `:lint` gate now lints. It runs the linters that a
repository declares as `:lint/linters` in `.miniforge/config.edn`. The gate
reads that file at the task's base commit and runs each linter over the
changed files whose extension the linter lists. A nonzero exit denies the
attempt, and the linter's output goes into the implementer's next prompt.
Miniforge does not name a linter itself.

The check is the one the `:repo-lint` gate ran (added in #2700 and wired into
implement in #2716). `:repo-lint` is folded into `:lint`, so implement runs
one lint gate with one declaration.

This repository now tracks `.miniforge/config.edn`. It declares clj-kondo,
run by `bb lint:kondo-files` with `--fail-level error`, so an error denies an
attempt and a warning does not.

## Motivation

Linux dogfood run 27 (`rn-11-tool-operational-semantics`, `:simple` workflow,
main 817f2088b) completed 5/5 tasks. Its output does not load:
`components/tool/src/ai/miniforge/tool/operational.clj` held
`(defonce ^{...} circuit-breakers "docstring" (atom {}))` twice, which throws
ArityException. `clj-kondo --lint` on that file reports
`clojure.core/defonce is called with 3 args but expects 2` as an error.
Every implement round's `:lint` gate passed, in 8-18 ms.

The trace, checked against current main (054da05):

1. `:lint` never ran a linter. With `:policy-packs` in ctx, it ran
   `policy-pack/check-artifact`. The one production code path that sets
   `:policy-packs` on a ctx is deployment's provision phase
   (`phase_deployment/provision.clj`), and its gates are
   `[:policy-pack :provision-validated]`, never `:lint`. Without packs, it called
   `check-unused-vars`, which returned `[]`. `gate/capabilities.clj` and
   `:lint/description` still described it as a clj-kondo gate.
2. Implement gates see the curated, paths-only artifact. They do not see file
   contents (`implement-result/lightweight-curated-artifact`). A gate that
   lints has to read the checkout. `:syntax` has done that since #2693, and
   `:repo-lint` did too. Implement puts `:execution/task-base-refs` on the
   ctx and `:code/base-refs` on the output, so the base resolves.
3. On main, this repository declared no linters, so `:repo-lint` passed too.

## Operator decisions

- The linter comes from config. clj-kondo lints Clojure only, and miniforge
  must not assume Clojure output.
- Files come from the worktree checkout: the changed paths against the task
  base.
- Fail on clj-kondo errors only, so warnings do not drip-feed redirects.
- One gate and one declaration: `:lint` takes over `:repo-lint`'s reader and
  runner.
- Lint becomes mandatory only through an explicit config flag,
  `:lint/required? true`. That flag lands in the follow-up PR (see below), to
  keep this one within the PR budget.

This supersedes decision 2 of open PR #2690 ("the implement `:lint` gate is
removed in a follow-up PR, because it runs no linter"). `:lint` now runs one.
`:load` from #2690 is complementary. It catches what only loading finds,
such as a var the required namespace does not define. Both PRs change
implement's gate vector in `defaults.edn` and canonical-sdlc, so whichever
merges second needs a one-line rebase.

## Changes in Detail

1. **Namespaces.** `gate/repo_lint/{check,command,declaration,finding}.clj`
   move to `gate/lint/`. Their message keys move from `:repo-lint/*` to
   `:lint/*`, error types from `:repo-lint-*` to `:lint-*`, and the
   declaration key from `:repo-lint/linters` to `:lint/linters`.
2. **`gate/lint.clj`** only registers `:lint` with `lint.check/check-lint`.
   The stub (`extract-content-str`, `check-unused-vars`) is deleted, along
   with the policy-pack branch, which nothing reached, and `repair-lint`,
   which always reported failure. `:repair nil` reports the same failure
   through `gate/repair-gate`. Message keys `:lint/repair-requires-llm`,
   `:lint/policy-check-nil` and `:lint/policy-check-threw` go with them.
3. **`:repo-lint` is gone.** It is removed from the registry, from
   `interface.clj`'s requires, from implement's default gates and from
   canonical-sdlc's implement gates.
4. **Messages.** `:lint/description` and `:capability/lint-description` now
   name the declared linters instead of clj-kondo.
5. **`.miniforge/config.edn`** (new, tracked) declares clj-kondo:
   - extensions: `.clj`, `.cljc`, `.cljs`, `.bb`, `.edn`
   - command: `bb lint:kondo-files`
   - timeout: 120 s
6. **`bb lint:kondo-files`** (`tasks/lint.clj` `kondo-files`) reads the
   workspace's source trees (`components/*/src`, `bases/*/src`,
   `projects/*/src`, `development/src`, `tasks`) into a temp clj-kondo cache
   with `--dependencies`. It then lints the given files against that cache
   with `--fail-level error` and deletes the cache. That takes about 5 s
   here. Neither simpler choice works:
   - clj-kondo's default cache, `.clj-kondo/.cache` in the worktree, keeps an
     earlier round's arities. When an agent rewrites a function and later
     restores it, the cache still holds the rewritten arity, and the gate
     denies a correct caller.
   - `--cache false`, this PR's first version, knows only the arities of the
     files it lints. A changed file calling a namespace the change leaves
     alone with the wrong arity passes. Copilot found this; it reproduced.
7. **A single-file artifact.** The `:lint` capability gives the gate a
   policy rule's per-file artifact (`{:artifact/path p}`). `check-lint` now
   lints only that file among the changed ones, as `:syntax` already does.
   Before, it linted the whole change for each such artifact. Copilot found
   this too.
8. **`.gitignore`** ignores `/.miniforge/*` except `config.edn`, and still
   ignores every nested `.miniforge/`. Checked with `git check-ignore`:
   `state.edn` and `runs/*.edn` stay ignored.
9. **CI.** The test job's setup-clojure step installs the pinned clj-kondo,
   because the integration test runs it.
10. **Work specs.**

- `repo-lint-stratum-declaration.spec.edn` becomes
     `lint-stratum-declaration.spec.edn`. It now adds a stratum-lint entry
     beside clj-kondo instead of creating the file.
- `policy-gate-compiler.spec.edn`'s header now states what `:lint` does
     today.
- The `QUEUE.md` row is updated.

## Behaviour changes

- **In this repository**, an implement attempt fails `:lint` when clj-kondo
  reports an error in a changed `.clj`, `.cljc`, `.cljs`, `.bb` or `.edn`
  file.
- **Pre-existing errors.** Across the 4984 tracked files with those
  extensions, two have error-level findings today:
  `examples/demo-polyglot-repo/src/core.clj` and
  `scripts/refresh-cost-table-test.bb`. A task that changes either one is
  denied for findings it did not add.
- **bb and clj-kondo must be where the checkout is.** That means on the host
  for local runs, and in the capsule for governed runs. The `:clojure` task
  image ships both; the `:minimal` and default images do not. Where one is
  missing, the linter cannot start and `:lint` denies with "could not start
  in this environment", as `:repo-lint` did for any declared command.
- **bb resolves `bb.edn`'s `:deps` on its first run in a checkout.** These are
  the bblgum git dep and the local `projects/bb-utils`. A capsule with no
  route to GitHub and no warm `~/.gitlibs` fails to start the task, and
  `:lint` denies. Not tested in a capsule here. The planned stratum-lint
  entry (`bb lint:stratum-files`) has the same need.
- **Each lint run costs about 5 s** for the fresh cache, once per implement
  round that changes a Clojure file.
- **What the agent can edit.** The declaration is read only at the base. The
  command it names runs from the worktree, so an agent can weaken it there:
  `.clj-kondo/config.edn` (for example, turning `:invalid-arity` off),
  `tasks/lint.clj` or `bb.edn`. Every such edit shows in the diff that
  verify and review read.
- **Workflows that name `:repo-lint`** get an `:unknown-gate` failure. No
  shipped workflow does.
- **Repos with `:repo-lint/linters`** must rename the key to
  `:lint/linters`. Until they do, their declaration is ignored and `:lint`
  passes.
- **Operators with an untracked local `.miniforge/config.edn`** will get a
  conflict on pull. N9 §4.1 makes this file repo-local config, so tracking it
  is the intended shape.
- **Undeclared repos** still pass `:lint` silently, as `:repo-lint` did. The
  `:lint/required?` follow-up adds the warning and the opt-in denial.

## What this does not change (follow-ups)

- **`:lint/required? true`**, already written. It denies when no linter is
  declared, or when a changed file has an extension no linter covers. It also
  warns when a repo declares nothing.
- **Verify's `:pre-verify-lint`** still runs the repo-analyzer fingerprints
  (`clj-kondo --lint src`). In a Polylith workspace that lints nothing. The
  next PR runs the `:lint` declaration over the checkout's changed files
  there.
- **`gate/capabilities.clj`** still says its `:lint` capability wraps "the
  clj-kondo lint gate" and tags it `:tool :clj-kondo`. Any edit to that file
  trips stratum-lint SL003: it already has 7 layers. A follow-up splits the
  file and fixes these lines.
- **`work/policy-gate-compiler.spec.edn`** (a blocker) still asks to "bind
  policy-pack `:lint` … to clj-kondo" and to "reuse the clj-kondo invocation
  gate `:pre-verify-lint` already makes". That conflicts with linters coming
  from config. Re-scoping it is the operator's call. This PR only corrects
  its statement of what `:lint` does today.
- **`loop/gates.clj` `LintGate`** is a separate placeholder in the loop
  component. It is not touched here.
- **The `:syntax` half of the brief** was already true on main. Since #2693,
  `:syntax` reads the checkout, and `syntax_test.clj`'s
  `a-changed-file-that-does-not-read-fails-test` denies an unbalanced form
  given a paths-only artifact.

## Testing Plan

- **`lint_integration_test.clj`** (projects/miniforge) runs the gate in a
  detached `git worktree` of this repository at HEAD, as a task's worktree,
  so the committed declaration runs the committed bb task:
  - Run 27's `defonce` source is denied, with clj-kondo's "defonce is called
    with 3 args but expects 2", naming the file.
  - A warning-only file passes.
  - A new caller one arg short into a namespace the change leaves alone is
    denied with "called with 2 args but expects 3".
  - A two-round case passes: round 1 changes a function's arity and round 2
    restores it while changing its caller.
  - A linter past its deadline denies.
- **Mutants checked:**
  - On the unchanged-namespace case in a worktree, the old
    `clj-kondo --cache false --fail-level error --lint` exits 0, and
    `bb lint:kondo-files` exits 3.
  - With the old command, dropping `--fail-level error` failed the warning
    case, and dropping `--cache false` failed the two-round case with a
    stale "expects 2".
- **`lint/check_test.clj`**: `test-an-artifact-naming-a-file-is-linted-alone`
  covers the single-file artifact. Without the filter, its clean-file case
  is denied for the other changed file.
- **`lint/check_test.clj`** (renamed from `repo_lint_test.clj`) runs every
  `:repo-lint` case against `:lint`.
- **Wiring:**
  - `lint_wiring_test` pins `:lint` in canonical-sdlc's implement.
  - `implement_test` pins the default gate vector.
  - `lint_redirect_integration_test` checks that the linter's output and
    `[lint]` reach the redirect prompt.
- **Runs:**
  - The gate component's tests, `policy-pack.detection-test`,
    `implement-test` and `lint-wiring-test` (414 tests) pass under a UTF-8
    locale.
  - Without a locale, three file-name tests fail in this container because
    `é` does not round-trip. They are unrelated to this change.
  - `workflow.runner-integration-test` passes.
  - After the Copilot fixes: `lint.check-test` (14 tests) and
    `lint-integration-test` (4 tests, 46 s) pass.
  - `bb pre-commit` passes on every commit.
  - `bb pr-budget` reports 577 / 600.

## Deployment Plan

Merges to main. Dogfood runs on a base that includes this commit lint every
Clojure change with clj-kondo. Local runs need bb and clj-kondo on the host.
Governed runs need the `:clojure` image.

## Related

- #2700, #2716: the `:repo-lint` gate this folds in.
- #2690: `:load` gate. This supersedes its decision 2.
- #2693: `:syntax` reads the checkout.
- Linux dogfood run 27.

## Checklist

- [x] Tests pass for the affected bricks and integration namespaces
- [x] Pre-commit passes on every commit (no `--no-verify`)
- [x] New behaviour has tests, including the run 27 regression
- [x] PR doc created
- [x] Under the PR budget (577 / 600)
