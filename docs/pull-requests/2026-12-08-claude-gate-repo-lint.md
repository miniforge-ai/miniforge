<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): :repo-lint runs the linters a repository declares

## Layer

Domain (gate component). Second of three stacked PRs for dogfood finding
56. It depends on `subprocess/run-bounded` (the first PR, merged). The
third PR wires the gate into the implement phase.

## Overview

Adds a generic `:repo-lint` gate. A repository declares its own lint
commands as data in `.miniforge/config.edn`. In this example the bb task
name is illustrative; no such task exists yet:

```clojure
{:repo-lint/linters
 [{:id         :stratum-lint
   :extensions ["clj" "cljc"]
   :command    ["bb" "lint:stratum-gate"]
   :timeout-ms 120000}]}   ; optional, default 5 min
```

For each linter, the gate passes the changed files with a declared extension
as arguments. Exit 0 passes. Any other ending denies with the linter's
output verbatim. A repository that declares nothing passes silently.

## Motivation

Dogfood finding 56 (run 15 of `work/n08-privacy-retention.spec.edn`):

- Task worktrees commit hook-free on purpose (`hook-free-git-args`:
  `core.hooksPath=/dev/null`). This keeps a task from installing or
  triggering a hook.
- As a result, the repository's pre-commit stratum-lint (`--fix` followed
  by the SL003 check) never runs on agent commits. No gate runs it either,
  because `:lint` is clj-kondo only.
- `privacy_filter.clj` had 4 layers (SL003). It passed the implement gates
  and four verify rounds. The reviewer flagged it after a 10.8-minute
  review, which cost redirect 4 of 5.

## Decision

Options considered (from the finding):

1. **A gate that runs a repository-declared lint command, in the implement
   gates.** Chosen. The gate set stays generic, because the repository
   names its tools and the gate hard-codes none. The implementer sees the
   output on its next attempt, before verify and review spend time on the
   change.
2. **Run stratum-lint `--fix` plus the post-fix check when the repository
   declares it.** Folded into option 1. It is this repository's declared
   command (a bb task that runs `--fix` and then the plain check over its
   arguments), not gate code. The third PR's work spec covers it.
3. **Give the reviewer the stratum-lint output.** Deferred. It improves the
   review but still costs a redirect. With option 1, a change reaches review
   only after the linter has passed, and `--fix` normalizes the headings the
   reviewer misread.

The hook-free commit is unchanged.

## Changes in Detail

- `repo-lint/declaration.clj`: reads `:repo-lint/linters` **at the task's
  base commit only**, never from the worktree. A declaration the agent could
  rewrite would be a check it could switch off, the same reason commits are
  hook-free. It lists the base tree before it reads the file. A missing file
  means no declaration. A listed file that git cannot read, or that is not
  one EDN map, is `:unreadable`. The text is read by
  `config.interface.file/parse-config`, the config component's strict
  reader, so a second form after the map is
  an error rather than silently ignored. If git cannot list the base, the
  result is `:unlisted`. Changed paths are the base diff (ACMRT) plus
  untracked unignored files, so an earlier attempt that is already
  committed is still linted. `T` covers a type change, such as a tracked
  symlink replaced by a regular file.
- `repo-lint/command.clj`: in governed runs, executes through
  `:execution/execute-fn` in `:execution/capsule-workdir`, so the command
  runs in the capsule. Otherwise it runs on the host in the worktree under
  `subprocess/run-bounded`, with a 64 KiB cap on each stream. A path that
  starts with `-` is passed as `./-path`, so a file named `--version.clj`
  is linted, not obeyed.
- `repo-lint/finding.clj`: one gate error for each failing linter. It
  carries `:linter`, `:files`, `:exit`, and the message with the output
  (capped at 64 Ki characters).
- `repo-lint/check.clj`: the outcome table.

  | Situation | Result |
  |-----------|--------|
  | No `.miniforge/config.edn` at base, or no `:repo-lint/linters` | pass, silent |
  | Declared linter exits 0 (or no changed file matches) | pass |
  | Exits nonzero, times out, overflows, interrupted, cannot start | **deny** with output |
  | Declaration unreadable or fails the schema | **deny**, fix on the base branch |
  | Git cannot list the changed files | **deny** |
  | No worktree or executor, no base commit, or git cannot list the base | pass with a `:repo-lint-skipped` warning |

- `repo_lint.clj`: registry wiring only. `interface.clj` requires it.
- `shell_quote.clj`: `command-line` is the single-quoting that
  `git-change/run` already did inline, now shared with the executor path.
  The extraction lives in its own namespace because keeping it in
  `git_change.clj` pushed that file to 4 layers. The repository's own
  pre-commit stratum-lint caught this.
- `gate/deps.edn`: depends on `subprocess` and `config`. Every project that
  contains `gate` already contains both, and `config` does not depend on
  `gate`.
- `config/interface/file.clj`: exposes the existing `file/parse-config` as
  `parse-config`, so the gate reads the declaration with the same rules as
  every other miniforge config file. It goes in this sub-interface, not
  `config.interface`, because bb tasks such as `lsp-mcp-bridge` load
  `config.interface` on a classpath without `file-durability`; `bb
  check:bb-classpaths` caught the first placement.
- Messages: `:repo-lint/*` in the gate catalog.
- `projects/miniforge/deps.edn`: the `:integration` alias adds
  `components/gate/test`, for the integration test's fixtures.
  `development/test/test_runner_test.clj` pins that alias's roots, so it
  lists the new one.
- `gate/test/.../git_fixtures.clj`: `persist-attempt!` moves here from
  `stale_references_test.clj`, since the repo-lint tests use it too
  (testing standard 400: a helper shared by test files lives in the
  fixtures namespace).

## Testing Plan

`repo_lint_test.clj` runs against real temporary git repositories from the
gate's shared `git_fixtures.clj`; each case takes under 100 ms. The
declared linter is a stand-in shell script that prints stratum-lint's exact
SL003 line for over-budget files:

- An added over-budget file denies. `:files` is exactly that file, the SL003
  line is in the message, and a changed `README.md` is never passed to the
  linter.
- An over-budget file at the base that the change leaves alone passes.
- An attempt committed earlier is still linted.
- Rewriting the declaration in the worktree to `["true"]` still denies.
- No declaration, or an empty config file, passes silently.
- A schema-invalid or non-EDN declaration denies, and so does a config
  with a second form after the map.
- A tracked symlink replaced by an over-budget file denies.
- A command that cannot start denies.
- With no context, the gate passes with a warning.
- A governed run goes through the executor with the quoted command and the
  capsule workdir.
- A file named `--wide.clj` reaches the linter as `./--wide.clj`. The
  stand-in exits 0 on any option, as `--version` would.
- Git failures, injected through a failing executor:
  - `ls-tree` fails: skipped with a warning.
  - `cat-file` fails: denied.
  - `diff` fails: denied.

`projects/miniforge/test/.../gate/repo_lint_integration_test.clj` holds
the one case that waits out a deadline, as `frameworks/polylith` (dewey 310)
requires for tests of 100 ms or more: a linter past `:timeout-ms` denies and
names the deadline. It reuses the component test's fixtures, so the
project's `:integration` alias adds `components/gate/test`, as it already
does for `dag-executor`.

Mutation checks: removing the `./` prefix fails the option-name test.
Returning `[]` instead of nil for unlisted changes fails the git-failure
test. On the previous declaration reader (first form only, `ACMR`), the
second-form and symlink tests both fail.

All 30 gate test files pass on the current main: 314 tests, 0 failures. Each commit passes
`bb commit-budget`, `bb lint:clj`, and `bb lint:stratum`. Full `bb
pre-commit` passes on the last commit.

## Known Limits

`:timeout-ms` bounds the linter on the host. In governed runs it is passed
as `:timeout-ms` to `:execution/execute-fn`, and two existing executor
adapters do not fully honor it:

- Kubernetes: `exec-in-pod` ignores its options, and `run-kubectl` waits on
  `shell/sh`, so the call has no deadline.
- OCI CLI (Docker, Podman, nerdctl): the deadline stops the host CLI
  process tree. The command inside the container is not in that tree and
  runs on until the container is released, as `oci_cli/process.clj`
  (`stopping-drains`) already documents.

Verify's capsule test run uses the same `execute-fn` contract and has the
same limits. The fix belongs in the dag-executor adapters, a separate
stratum from this gate.

## Deployment Plan

No phase runs `:repo-lint` until the third PR adds it to the implement gates.
Repositories without a declaration are unaffected even then.

## Security Considerations

- The declaration is read only at the base commit, so the agent cannot
  choose or neutralize the command.
- In governed mode the command runs in the task capsule, the same isolation
  boundary as the agent's own commands. In local mode it runs on the host,
  where local mode already runs the agent unisolated.
- A declared command may itself read files from the worktree, such as a bb
  task defined in the worktree's `bb.edn`. An agent can then weaken the check
  by editing those files. That edit is visible in the diff that verify and
  review read. A declaration that pins its tool (for example, a git
  dependency by SHA) avoids this.

## Related Issues/PRs

- Depends on: `feat(subprocess): run one command to its end under a deadline`
  (miniforge-ai/miniforge#2687, merged).
- Next: wiring into the implement gates, the acceptance test (an SL003 file
  denied before verify, with the output in the implementer's redirect
  prompt), and the work spec for this repository's own declaration.

## Checklist

- [x] Tests with code
- [x] Apache header
- [x] Layer budget (stratum-lint clean)
- [x] Under the commit budget. The PR budget is overridden at 649/600: most
  of the excess is stratum-lint `--fix` moving one unchanged
  `stale_references_test` deftest after `persist-attempt!` moved to the
  shared fixtures (rationale in the PR description).
