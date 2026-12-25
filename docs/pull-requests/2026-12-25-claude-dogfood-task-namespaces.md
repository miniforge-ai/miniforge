<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(tasks): dogfood's environment checks get their own namespace

## Overview

`tasks/dogfood.clj` holds the `bb dogfood`, `bb dogfood:check` and
`bb dogfood:dry-run` tasks and every helper they use. It has no layer
headings on main. The stratum autofix, which the pre-commit hook and
the `:lint` gate both run, infers its layers from the call graph. The
helpers form a chain (`command-available?` → `gh-authenticated?` →
`resolve-github-auth`) under `prerequisite-status`, `check` and
`dry-run` sit above that, and `run` calls `check`, so the autofix finds
6 layers against rule 210's limit of 3.

The helpers move unchanged to two new namespaces:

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

## Motivation

The pre-commit stratum lint runs the autofix on every staged Clojure
file, then fails on any finding left. So it rejects a commit that
touches a file over the layer limit, whether or not the commit added a
layer. Any change to
the dogfood tasks is blocked until this file is split. A follow-up PR
makes `bb dogfood` pass run flags through to `bb miniforge run`.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/dogfood_env.clj` (new) | `command-available?`, `gh-authenticated?`, `resolve-github-auth`, `git-clean?`, `backends-edn-path`, `user-config-path`, `miniforge-home`, `stream-dump-path`, `read-edn-file`, `configured-backend` and `backend-command`. Each body is identical to its form on main. The ones `dogfood` calls are now public, and the three of those that were private and had no docstring get one stating their contract (rule 009). |
| `tasks/dogfood_command.clj` (new) | `default-spec-path`, `resolve-spec-path` and `shell-single-quote`, each body identical to its form on main. The two that `dogfood` calls are now public, and `resolve-spec-path` gets a docstring stating its contract (rule 009). |
| `tasks/dogfood.clj` | Requires the two namespaces and calls the moved helpers through them. `clojure.edn` and `clojure.string` are no longer required, because nothing left in the file uses them. It gains the Layer 0–2 headings and stratum labels the autofix adds, which rule 210 requires. |
| `DOGFOODING.md` | The default spec is now in `tasks/dogfood_command.clj`. |

The first commit adds the two namespaces as copies. The second switches
`dogfood.clj` to them and deletes the originals. A file over the layer
limit can only be touched by a commit that leaves it within the limit,
and doing both in one commit would exceed the 200-line commit budget.

## Testing Plan

- Each moved form was compared with its form on main and is identical,
  apart from the stratum labels the lint autofix adds, and the dropped
  `-` or `^:private` and the new docstrings on the helpers `dogfood`
  calls. In
  `prerequisite-status`, `dry-run` and `run` only the moved helpers'
  call sites change.
- `bb dogfood:dry-run <spec>` and `bb dogfood:check <spec>` print the
  same output before and after the change, apart from the stream-dump
  timestamp.
- clj-kondo reports nothing on the changed files.
  `bb lint:stratum-files` reports no findings on the three namespaces,
  and running it again leaves them unchanged.
- On a copy of main's `tasks/dogfood.clj`, `bb lint:stratum-files`
  reports `SL003 file uses 6 distinct layers (max 3)`.

This is a pure restructuring with no behaviour change (rule 716). No
tests cover these tasks today. The follow-up PR adds tests for the
argument handling it changes.

## Deployment Plan

None. No behaviour changes.

## Related Issues/PRs

- A follow-up makes `bb dogfood` forward run flags to
  `bb miniforge run`. It depends on this PR.

## Checklist

- [x] Apache 2.0 header on the new namespaces
- [x] Each moved form's body identical to its form on main
- [x] `bb lint:stratum-files` reports no findings on the three namespaces
- [x] clj-kondo clean on changed files
- [x] `bb dogfood:dry-run` and `bb dogfood:check` output unchanged
