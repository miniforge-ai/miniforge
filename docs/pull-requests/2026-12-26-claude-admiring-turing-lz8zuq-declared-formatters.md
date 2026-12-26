<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): :format runs the formatters a repository declares

## Overview

The implement phase's `:format` gate now runs the formatter commands that a repository declares as `:format/formatters`
in `.miniforge/config.edn`. It runs them over the files the change touches and rewrites those files in place, and the
phase's boundary commit keeps what they wrote. A repository that declares no formatter is left untouched. This
repository declares none, so its own runs stay unformatted.

- **Base branch:** `main`
- **Depends on:** #3453, which deleted the gate's unreachable LSP formatting

The PR doc is named with a `-declared-formatters` suffix: #3453's doc already holds this date and branch name.

## Motivation

- After #3453 the gate runs no formatter. The operator chose repository-declared formatter commands, run as `:lint` runs
  declared linters, over making clojure-lsp formatting run.
- `work/policy-gate-compiler.spec.edn` (#3409) already fixed the declaration's name and shape for the `:format` policy
  capability: `:format/formatters`, entries shaped like `:lint/linters` entries. It left out of scope "running the
  declared formatters as an implement gate or in a fixing mode". This PR is that gate.

## Changes in Detail

| File | Change |
|------|--------|
| `components/gate/src/ai/miniforge/gate/lint/declaration.clj` | New `config-at-base`, which reads the given keys of the config at the base commit against a schema. `declaration` is `:lint`'s use of it. |
| `components/gate/src/ai/miniforge/gate/lint/finding.clj`, `lint/base.clj` | `run-error` takes an error kind: the error's type and its message for each way a run ends. `lint-kind` holds the values it used before, and `lint.base` passes it. |
| `components/gate/src/ai/miniforge/gate/format/check.clj` | New: the `:format` check. |
| `components/gate/src/ai/miniforge/gate/format.clj` | The gate's registration, as `gate.lint`'s, checking with `format.check/check-format`. |
| `components/gate/resources/config/gate/messages/en-US.edn` | `:format/description`, and the gate's messages for each outcome below. |
| `components/gate/test/ai/miniforge/gate/format_test.clj` | 12 tests against temp git repos, with stand-in sh formatters, including changed links, a failing link check, and a formatter that floods its output. |
| `components/gate/test/ai/miniforge/gate/interface_test.clj` | #2376's test that `check-gates` counts a `response/success` result as passed now runs a stand-in gate: `:format` no longer returns that shape. |
| `components/gate/test/ai/miniforge/gate/git_fixtures.clj`, `lint/finding_test.clj` | The fake capsule returns stderr, which the capsule runner reads its exit marker from, as a real capsule does. `finding_test` passes `lint-kind`. |
| `docs/configuration.md` | New section, Repository linters and formatters, covering `:lint/linters` and `:format/formatters`. The list of configuration sources names them. |
| `work/policy-gate-compiler.spec.edn` | Lists the gate under "Already on main", has the capability read the declaration as the gate does, and drops the gate from out of scope. |

### What the gate does

| Situation | Result |
|-----------|--------|
| No worktree path or executor in the context | Passes, with a `:format-skipped` warning |
| The base commit cannot be resolved, or git cannot list it | Passes, with a `:format-skipped` warning |
| No config file, no `:format/formatters`, or an empty vector | Passes, with no warning, and nothing runs |
| The config is not one EDN map, or `:format/formatters` fails its schema | Denies (`:format-declaration`) |
| Git cannot list the changed files, or the check for links cannot run | Denies (`:format-unlisted-changes`) |
| A changed path is a symbolic link, passes through one, is hard-linked, is not a regular file, or is not UTF-8 | No formatter is given it |
| A formatter exits nonzero | Denies (`:format-failed`) with its output; the formatters after it still run |
| A formatter times out, is interrupted, cannot start, is ended by a signal, or is stopped for writing more output than the gate keeps | Denies (`:format-failed`), marked `:check/unfinished`, as `:lint` marks its first three. Implement ends the run when every failed gate's errors are unfinished (`phase.interface.gate/unfinished-reason`); otherwise it returns the other findings to the implementer |
| Every formatter that covers a changed file exits 0 | Passes |

- Formatters run in declared order, each over the changed files whose extension it lists, so each sees what the one
  before it wrote. Commands, timeouts and re-runs follow `lint.command/run-linter`: in the capsule in governed runs,
  otherwise on the host.
- The gate takes `:lint`'s result shape, so its warnings and errors reach the phase.
- Three things `:lint` has are left out:
  - `:format/required?`.
  - Comparison against the base commit's findings, since a formatter's failure is not a list of findings.
  - The per-file `:artifact/path` mode, which serves the policy capability and not this gate.

### Traced

- **Order.** Implement's default gates are `[:syntax :load :format :lint ...]` (`phase/defaults.edn`), and
  `check-gates` runs them in order, so `:lint` checks formatted files.
- **Commit.** `runner-phase-step/execute-phase` persists the workspace after the phase step that runs the gates. A
  formatter's writes therefore land in the phase's boundary commit. When a gate other than `:no-secrets` denies, that
  commit is made but not pushed (`persist-workspace-at-phase-boundary!`).
- **N4 §3.1.1.** A capability must not write the checkout, and this gate does. No capability runs it.
  - The `:format` capability is `gate.capabilities.format`, which is unchanged.
  - `gate.capabilities` requires `gate.format` only so that the gate is registered.
- **Callers.** Only implement's defaults name `:format`. No EDN gate list elsewhere does, and the PR fix loop runs
  `[:syntax :no-secrets]`.

### Behavior changes

- A repository that declares `:format/formatters` on its base branch gets the changed files rewritten in implement.
- `:format` returns `{:passed? ...}` with errors and warnings, not `response/success`. Where it cannot run (no worktree
  or base) it now warns, where it passed silently before.
- A config that does not read as one EDN map now denies both `:lint` and `:format`, since each fails closed on its own.
- A formatter stopped at its deadline or for its output can leave a file partly rewritten; its denial says so.
- `git diff --diff-filter=ACMRT` lists an added link and a file that became one. A formatter that rewrites in place
  follows the link, so the gate gives formatters only paths that `realpath` resolves to themselves and that `find`
  sees as regular files with one link, checked where the checkout is (host or capsule). It writes through a hard
  link the same way. Alpine's busybox, the capsule images' base, enables `find`'s `-type`, `-prune` and `-links`.
  The check's output is NUL-separated, so a name ending in a carriage return is not read as another file's. Once a
  path is a regular file and not a link, `realpath` and `find` have no reason to fail on it, so either failing ends
  the check nonzero and the gate denies: a `find` without `-links` cannot let changes through unformatted.
  A changed name that is not UTF-8 decodes with U+FFFD in place of its bytes, and that text names another file,
  so a path holding U+FFFD is left out. A JVM whose argument encoding is not UTF-8 hands the check a changed name
  (`é` becomes `?`), so only names the check printed back as given are kept.
  `:lint` still gives its linters every changed path, links and undecodable names included, and a declared linter
  can rewrite too: this repository's `.miniforge/config.edn` runs stratum-lint with `--fix`. That predates this PR;
  giving `:lint` the same check is a separate change.
- A linter stopped for its output printed findings until then, so `:lint` keeps that a failure to repair. A
  formatter's output is not what it found, so `:format` marks the same ending unfinished. Each error kind now holds
  its own set of unfinished endings (`:unfinished`).
- Merged with #3482, which gave linters `:scope :repository` and made a run a signal ended unfinished. Each error
  kind names a `:killed` message, and a signal ends any kind's run unfinished. `:format/formatters` takes a
  `:lint/linters` entry without `:scope`: a formatter rewrites the files it is given, so a whole-repository mode
  would mean nothing.

## Testing Plan

- `format_test`: 14 tests.
  - Every behavior test fails or errors against #3453's gate: 19 failures and 4 errors.
  - The link and output-flood tests also fail on this PR's first head: a formatter overwrote a file outside the
    checkout and an unchanged tracked file, on the host and in the capsule, and a flooded run was not unfinished.
  - The failing-link-check test fails on the second head (d93243d0): with a `find` that exits 1, the gate passed
    without running the formatter.
  - The two passing-path tests also fail there, because #3453's gate returns `response/success`.
  - The undecodable-name test fails on f5be4560, on the host and in the capsule: a changed `src/<0xff>.clj`
    made the formatter rewrite the unchanged `src/<U+FFFD>.clj`.
  - Checked by hand under `LC_ALL=C`, where the JVM encodes arguments as ASCII: on f5be4560, a changed
    `src/é.clj` made the formatter rewrite an unchanged `src/?.clj`; with this fix, it does not.
- Under `LC_ALL=C.UTF-8`, 841 tests and 4070 assertions pass (on main with #3482 merged in), with no failures. They cover:
  - the gate brick's, phase-software-factory's, and the phase-registry test namespaces (85);
  - the `projects/miniforge` lint-redirect and lint integration tests, which drive implement's default gates.
- `bb pre-commit` passed for each commit, run by hand: this clone has no git hooks installed.

## Deployment Plan

None. A repository opts in by declaring `:format/formatters` on its base branch.

## Related Issues/PRs

- #3453: deleted the gate's LSP formatting (dependency).
- #3409: the policy-gate-compiler spec's declared formatters for the `:format` capability.
- #3411: `CONTRIBUTING.md` no longer claims a Clojure formatter runs.
- #2807: re-scoped the spec's `:lint` capability to the declared linters.
- #3241: N4 §3.1.1's declared-tool exception.

## Checklist

- [x] New behavior pinned by tests that fail on the previous gate
- [x] `bb pre-commit` passes (no `--no-verify`)
- [x] User doc for the new key (`docs/configuration.md`)
- [x] Work spec updated so it does not send an agent to rebuild the gate
- [ ] CI green
- [ ] Copilot review addressed
