<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): a work spec for a declared linter that cannot run

## Overview

This PR adds `work/lint-linter-that-cannot-run.spec.edn`. The spec asks the
`:lint` gate to report a declared linter that cannot run on the host as a
check that never finished. Today the gate reports it as findings for the
implementer to fix.

## Motivation

Dogfood run `da5b640c` (2026-12-27) ran on a Linux host new to this
repository. It had no `clj-kondo` on PATH and no git credentials for the
`stratum-lint` git dependency. `mf doctor` passed.

The first implement turn used 1,302,192 tokens. The `:lint` gate then denied
with two errors:

1. `clj-kondo`: the bb task could not start the program.
2. `stratum-lint`: the bb task could not build its classpath, because git
   could not clone the dependency.

Both errors had the `:lint/failed` wording, which asks the implementer to fix
every finding in the output. The phase failed and implement started again with
those errors in its prompt. No edit to the task's files can install a program
or supply a credential. The second turn's gate passed only because the host
got both in the meantime.

N4 §3.5.1 says a check that cannot run is a rule failure, that its message
names the execution failure, and that it is not auto-repairable.

## Changes in Detail

1. `work/lint-linter-that-cannot-run.spec.edn`: the new spec. Tier high, theme
   `dogfood-resilience`. Its scope is `lint/base.clj`, `lint/finding.clj`, the
   gate message catalog and two test files.
2. `work/QUEUE.md`: regenerated, with one new row.

The spec's rule: a failed run that names none of its files gets a base run,
as a run with findings does. When the base run fails the same way, the error
carries `:check/unfinished`. Implement then ends with
`:implement/check-unfinished` instead of another agent turn.

The same way means three things. The base run exits non-zero. It names none
of its files. It prints each line of the failed run, unchanged, as
`repository-outcome` compares lines. A failed run with a line the base run
lacks stays an ordinary denial, because an edit may be able to repair it. A
line that differs only in a digit counts as lacking.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists it under `dogfood-resilience` at tier high.
3. Each statement about the code was checked against `main`:
   `lint.check/linter-entries`, `lint-base/outcome`,
   `lint-base/repository-outcome`, `lint-base/split-by-base`,
   `finding/run-error`,
   `finding/lint-kind`, `phase.interface.gate/unfinished-reason` and the
   implement phase's `:implement/check-unfinished` verdict.
4. The run's numbers and errors come from its log and its
   `gate-history.edn`.

## Deployment Plan

No deployment steps. Only a work spec and the generated queue change.

## Related Issues/PRs

1. `work/tech-registry-doctor-repo-scoped-bootstrap.spec.edn` covers the
   other half: `mf doctor` finding a missing tool before the run starts.
2. [#3241](https://github.com/miniforge-ai/miniforge/pull/3241) added the
   declared-tool exception to N4 §3.1.1.

## Checklist

1. The spec has a normative anchor: N4 §3.5.1 and §3.1.1.
2. Each acceptance criterion is one test.
3. No statement about the code is out of date.
