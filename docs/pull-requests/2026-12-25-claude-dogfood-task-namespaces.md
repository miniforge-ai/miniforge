<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(tasks): dogfood's helpers get their own namespaces

## Overview

`tasks/dogfood.clj` holds the `bb dogfood`, `bb dogfood:check` and
`bb dogfood:dry-run` tasks and every helper they use. It has no layer
headings on main. The stratum autofix, which the pre-commit hook and
the `:lint` gate both run, infers its layers from the call graph:
`command-available?` → `gh-authenticated?` → `resolve-github-auth` →
`prerequisite-status` → `check` → `run`. That is 6 layers against
rule 210's limit of 3.

The helpers move to two new namespaces:

- `dogfood-env` (`tasks/dogfood_env.clj`): what the tasks read from the
  environment. That covers GitHub auth, whether the tracked tree is
  clean, the configured LLM backend and its command, and the per-run
  stream-dump path. It uses 3 layers.
- `dogfood-command` (`tasks/dogfood_command.clj`): the default spec,
  the spec path the arguments name, and the shell quoting of the
  printed command. It uses 2 layers.

`tasks/dogfood.clj` keeps `prerequisite-status`, `check`, `dry-run` and
`run`, calls the moved helpers through their new namespaces, and drops
to 3 layers.

Five behaviours change.

The default spec, used when `bb dogfood` gets no arguments, was `work/event-log-tool-visibility.spec.edn`. #950 moved
that spec to `work/done/`, so on main `bb dogfood` with no arguments
fails its own `spec-exists` check. The constant's docstring says it
follows the top ready row of the dogfood-resilience theme in
`work/QUEUE.md`, which is now
`work/agent-stream-watchdog-and-resume.spec.edn`. The default names
that spec.
A new test checks that the default spec exists, so the PR that
later moves it to `work/done/` fails CI until the default names the
next ready spec.

A blank `MINIFORGE_HOME` now counts as unset, as the CLI reads it
(`config.user/miniforge-home-override`). On main, `bb dogfood` with
`MINIFORGE_HOME=` read `/config.edn` and created `/stream-dumps`.

A backend in the user config written as a string or a symbol, as an
older `config set` wrote it, is now read as the keyword of its text,
as the CLI's `get-llm-backend` reads it. On main, a user config of
`{:llm {:backend "claude"}}` failed `bb dogfood:check`'s
`llm-backend` check even with Claude installed, because the command
lookup is keyed by keywords.

The backend check now follows a spec that names its own backend.
`miniforge run` uses a spec's `:spec/llm-backend` before
MINIFORGE_LLM_BACKEND and the user config. On main, dogfood checked
only those two and the shipped default, and `bb dogfood` refuses to start
when a check fails. A spec naming `:codex` on a machine with OpenCode
configured and only Codex installed was blocked from a run that
would work. A spec's value is taken as written, as the run takes it: a
run refuses a spec whose backend is not a keyword, so the check now
fails on `"codex"`, which it read as `:codex` before, and on `42`,
which made `check` and `dry-run` throw.

The backend check reads the backend registry `miniforge run` and
`miniforge doctor` use (`components/llm/resources/llm/backends.edn`)
in place of the CLI's display catalog. A backend passes when the
registry lists it and, if its entry is marked `:requires-cli?`, its
command is on PATH. On main the check failed `:anthropic-api`,
`:gemini-api`, `:openai-api`, `:openai-compat` and `:openrouter`,
which the catalog does not list, and failed `:ollama` without an
`ollama` executable, though a run reaches it over HTTP. The catalog is still read for the shipped default backend.

## Motivation

The pre-commit stratum lint runs the autofix on every staged Clojure
file, then fails on any finding left. So it rejects a commit that
touches a file over the layer limit, whether or not the commit added a
layer. Any change to the dogfood tasks is blocked until this file is
split. A follow-up PR makes `bb dogfood` pass run flags through to
`bb miniforge run`.

The moved helpers had no tests on main. Code that moves gets tests in
the move (rule 720), and writing them found the missing default spec.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/dogfood_env.clj` (new) | `command-available?`, `gh-authenticated?`, `resolve-github-auth`, `git-clean?`, `backends-edn-path`, `miniforge-home`, `stream-dump-path`, `read-edn-file`, `configured-backend` and `backend-command`. The ones `dogfood` calls are now public, and the three of those that were private and had no docstring get one stating their contract (rule 009). Two new helpers, `miniforge-home-override` and `backend-keyword`, read a MINIFORGE_HOME value and a configured backend the way the CLI does, and `miniforge-home` reads through the first. `configured-backend` becomes `run-backend`, which takes the spec path. It reads the spec, MINIFORGE_LLM_BACKEND and the user config, and the new `select-backend` chooses among them in the order `miniforge run` uses, taking the spec's value as written and reading the others through `backend-keyword`. `backend-command` now reads the runtime registry at the new `runtime-backends-path`, and returns a command only for an entry marked `:requires-cli?`; the new `known-backend?` says whether the registry lists a backend, and `backend-label` prints any value without throwing. The `user-config-path` def, which read MINIFORGE_HOME a second way, is gone: `run-backend` builds the path from `miniforge-home`. Every other body is identical to its form on main. |
| `tasks/dogfood_command.clj` (new) | `default-spec-path`, `resolve-spec-path` and `shell-single-quote`. Each body is identical to its form on main, except that `default-spec-path` names the spec above. The two that `dogfood` calls are now public, and `resolve-spec-path` gets a docstring stating its contract (rule 009). |
| `tasks/dogfood.clj` | Requires the two namespaces and calls the moved helpers through them. `prerequisite-status` passes the spec path to `run-backend` and checks the backend against the runtime registry. `check` says whether a failing backend is unknown or missing its command, and both `check` and `dry-run` print it with `backend-label`. The two new phrases in that line come from the bb-task catalog through `task-messages` (rule 050); the file's other prose is unchanged and moves to the catalog when the file is migrated. `clojure.edn` and `clojure.string` are no longer required, because nothing left in the file uses them. It gains the Layer 0–2 headings and stratum labels the autofix adds, which rule 210 requires. |
| `development/test/dogfood_command_test.clj` (new) | The first argument names the spec, the default spec exists, and shell quoting handles a space and a single quote. The default-spec test reads the repo, so it is marked `^:integration` (rule 400). |
| `development/test/dogfood_env_test.clj` (new) | `read-edn-file` returns a file's value, and nil for a missing file or one that is not EDN. `backend-command` names the command of a registry backend that runs through a CLI, also when the user config holds the backend as a string, and nil for one that needs no CLI or is not listed; `known-backend?` tells the two apart. `backend-label` prints a keyword, a string, a number and nil. A blank or missing MINIFORGE_HOME value counts as unset. A string, symbol or keyword backend reads as its keyword. `select-backend` takes the spec's backend over MINIFORGE_LLM_BACKEND, that over the user config, and the shipped default when none is set, and keeps a spec's string backend as a string. `run-backend` reads the backend an EDN spec file names. The CLI catalog's default backend is one the runtime registry lists; that test reads the repo, so it is marked `^:integration` (rule 400). |
| `tasks/config/bb-tasks/messages/system.edn` | Two keys for the backend line: `:dogfood/no-cli-needed` and `:dogfood/unknown-backend`. |
| `DOGFOODING.md` | The default spec is now in `tasks/dogfood_command.clj`. |

There are six commits. The first adds the two namespaces as copies.
The second switches `dogfood.clj` to them and deletes the originals.
The third fixes the default spec and adds the tests. The fourth reads
MINIFORGE_HOME and the configured backend the way the CLI does. The
fifth checks the backend the spec selects. The sixth checks a backend
against the runtime registry and takes the spec's value as written. A file over the
layer limit can only be touched by a commit that leaves it within the
limit, and doing the first two in one commit would exceed the 200-line
commit budget.

Known and left alone: `resolve-github-auth` counts a set but empty
`GITHUB_TOKEN` as a token, so `bb dogfood:check` passes its GitHub
check in that case. That behaviour is on main and does not change here.

Also left alone: a run also reads a workflow definition's own
`:llm-backend` before the spec's, and no shipped workflow sets one;
dogfood does not read it. Dogfood runs EDN specs, and every spec in
`work/` is EDN, so `run-backend` reads `:spec/llm-backend` from EDN
only. The `--backend` flag a run also takes arrives with the follow-up
that forwards run flags, and that PR adds it to `select-backend`.

## Testing Plan

- The new tests pass (11 tests, 34 assertions). With the default spec
  as it is on main, `read-edn-file` made to throw on bad EDN, and
  `backends-edn-path` pointed at a missing file, exactly the three
  matching tests fail. With `miniforge-home-override` and
  `backend-keyword` each returning its value unchanged, the two tests
  for them and the string-backend case of the command test fail.
  With `select-backend` not reading its value through
  `backend-keyword`, the two string-backend cases fail. With the spec
  left out of its sources, the spec cases of the order test and the
  `run-backend` test fail. With the user config ahead of
  MINIFORGE_LLM_BACKEND, the env-var case fails. With `backend-command`
  returning `:cmd` whatever `:requires-cli?` says, the no-CLI case of
  the command test fails. With `known-backend?` always true, the
  unlisted case of the command test and the non-keyword spec case of
  the order test fail. With the spec's value read through
  `backend-keyword`, the non-keyword spec case fails. With
  `backend-label` calling `name`, the label test fails on a namespaced
  keyword and a string, and throws on a number. `bb test:dev` skips only `^:external` tests,
  so the two `^:integration` tests run in CI.
- Each moved form was compared with its form on main and is identical,
  apart from the stratum labels the lint autofix adds, the dropped `-`
  or `^:private`, and the new docstrings on the helpers `dogfood`
  calls. In `prerequisite-status`, `dry-run` and `run` only the moved
  helpers' call sites change.
- After the second commit, on a clean tree, `bb dogfood:dry-run <spec>`,
  `bb dogfood:check <spec>` and `bb dogfood:dry-run` with no arguments
  print the same output as on main, apart from the stream-dump
  timestamp. After the third, `bb dogfood:check` with no arguments
  passes `spec-exists`.
- With `MINIFORGE_HOME=`, `bb dogfood:dry-run` printed
  `mkdir -p '/stream-dumps'` before the fourth commit and
  `~/.miniforge/stream-dumps` after it.
- With `MINIFORGE_HOME` pointed at a directory whose `config.edn` is
  `{:llm {:backend "claude"}}`, `bb dogfood:check` failed
  `llm-backend` before the fourth commit and passed it after.
- On a spec whose `:spec/llm-backend` is `:codex`, `bb dogfood:check`
  checked `opencode` before the fifth commit and `codex` after it. On
  the default spec, which names no backend, it checks the configured
  backend as before.
- With a spec naming each backend below, `bb dogfood:check` reported,
  before the sixth commit and after it: `:anthropic-api` failed
  (no command) and passes (no CLI needed); `:ollama` failed (`ollama`
  missing) and passes (no CLI needed); `"codex"` checked `codex` and
  fails as not a backend a run accepts; `42` threw a
  `ClassCastException` and fails the same way. `bb dogfood:dry-run`
  prints `"codex"` and `42` as written.
- clj-kondo reports nothing on the changed files.
  `task-messages-test` passes with the two new catalog keys: each has
  a caller, and each caller's key has an entry.
  `bb lint:stratum-files` reports no findings on the three namespaces
  or the two test files, and running it again leaves them unchanged.
- On a copy of main's `tasks/dogfood.clj`, `bb lint:stratum-files`
  reports `SL003 file uses 6 distinct layers (max 3)`.

## Deployment Plan

None. `bb dogfood` with no arguments now starts the default spec
instead of failing its spec check. A blank `MINIFORGE_HOME`, a string
or symbol backend in the user config, a spec that names its own
backend, and a backend that needs no CLI now work as they do in
`miniforge run`, and a spec backend a run would refuse now fails the
check. Every other invocation behaves as before.

## Related Issues/PRs

- #950 moved the old default spec to `work/done/`.
- A follow-up makes `bb dogfood` forward run flags to
  `bb miniforge run`. It depends on this PR.

## Checklist

- [x] Apache 2.0 header on the new namespaces and tests
- [x] Each moved form's body identical to its form on main, except the
  default spec's value, `miniforge-home` and `configured-backend`
  (now `run-backend`)
- [x] Tests for the moved helpers, each seen to fail when its behaviour
  breaks
- [x] `bb lint:stratum-files` reports no findings on the changed files
- [x] clj-kondo clean on changed files
- [x] `bb dogfood:dry-run` and `bb dogfood:check` output unchanged with
  a spec path that names no backend, for a configured backend that
  runs through a CLI
