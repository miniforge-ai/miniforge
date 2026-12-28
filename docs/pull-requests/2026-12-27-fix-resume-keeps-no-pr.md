<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a resumed run keeps the --no-pr choice of the run it resumes

## Overview

A run started with `--no-pr` now records that it opens no PRs, and a resume of it opens none. `mf resume` takes
`--no-pr` too, as `mf run --resume` already did without using it.

## Motivation

`mf run <spec> --no-pr` puts `:create-pr? false` in the run's execution options. The release phase and each DAG
sub-workflow read it there. The options are not in the run's checkpoint. `build-machine-snapshot` keeps the keys in
`persisted-execution-keys`. `:execution/opts` is not one of them, since it holds clients and callbacks. A resume
built its options without `:create-pr?`. So a run started with `--no-pr` and then resumed opened a PR at release, and
its observe phase started the PR monitor. The operator asked for neither.

Dogfood run `96ba417e` (2026-12-27) was started with `--no-pr` and failed in review. It was left unresumed for this
reason.

## Changes in Detail

1. `workflow/checkpoint_store_records.clj`: `:execution/create-pr?` is one of `persisted-execution-keys`. The docstring
   of `build-machine-snapshot` says what the key records and who reads it.
2. `workflow/context.clj`:
   1. `kept-options` gives the options a context keeps: without `:acting`, as before, and with `:create-pr? false` when
      the machine snapshot a resume starts from records `:execution/create-pr? false`.
   2. `execution-option-fields` gives the context's `:execution/opts`, and `:execution/create-pr? false` when those
      options turn PRs off. That second key is the one the snapshot saves.
   3. `create-context` and `restore-context` take both keys from it. They no longer set `:execution/opts` themselves.
      The two comments that said why `:acting` is left out of the options are now the docstring of `kept-options`.
3. `cli/main/commands/resume.clj`:
   1. `pr-creation-disabled?` is true when the recorded run's snapshot holds `:execution/create-pr? false`, or the
      resume was given `--no-pr`.
   2. `resume-workflow` then gives `run-pipeline` `:create-pr? false`. Otherwise it gives no `:create-pr?`, as before.
      The options map moved one column to the right inside a `cond->`; nothing else in it changed.
4. `cli/main.clj`: the `resume` command declares `--no-pr`.
5. `cli/messages/en-US.edn`: a `--no-pr` line under `resume` in the help text.
6. `context_test.clj` and the new `resume_no_pr_test.clj`: tests, listed under Testing Plan.
7. `work/done/resume-keeps-no-pr.spec.edn`: the work spec this change carries out, filed as done.

The help line lets the operator see that a resume takes the flag, and that a run started with it needs none.

### Decisions

1. Only an opt-out is recorded. A run with no option, or with PRs on, records nothing. A snapshot written before this
   change therefore reads like a run that set no option, and no format version changes.
2. A recorded opt-out is never turned back on. `kept-options` sets `:create-pr? false` whatever the resume's options
   say, and `--no-pr` on a resume can only add the restriction.
3. Both the workflow component and the CLI apply the record. `restore-context` covers a resume that hands
   `run-pipeline` the snapshot. `create-context` covers one that has a snapshot and no phase results, which starts a
   new machine (`runner-preparation/resumed-or-new-context`). A rewind drops the snapshot before
   `run-pipeline` is called: `--from-phase`, or a phase result that did not read. So the CLI reads the record from
   the run as recorded.
4. The operator's resume launcher (`resume-launcher/resume-argv`) passes no `--no-pr`. With the record it needs none.
5. `release-publish/create-pr-option` and `dag-sub-workflow/run-opens-prs?` are unchanged. They still read
   `[:execution/opts :create-pr?]`.

## Testing Plan

1. `context-test` passes: 6 tests, 31 assertions, 4 of the tests new. They build contexts and snapshots in memory and
   take 136 ms together. The new tests cover these cases:
   1. The snapshot of a run whose options turn PRs off records it, and holds no `:execution/opts`. The snapshot of a
      run with no option, or with PRs on, records nothing.
   2. A resume of a snapshot that records the opt-out gets `:create-pr? false`, with no option and with
      `:create-pr? true`, and its next snapshot records it again.
   3. A resume of a snapshot that records nothing sets no option. Resumed with PRs off, its next snapshot records it.
   4. `create-context` given the snapshot and no phase results, absent or nil, also turns PRs off.
   5. A failed run that opened no PRs: its second and third attempts open none, the third one asked to.
2. `resume-no-pr-test` passes: 4 tests, 9 assertions. They stub `run-pipeline`, start no workflow and reach no network.
   1. A run whose snapshot records the opt-out is resumed with `:create-pr? false`; one that records nothing, with no
      `:create-pr?`.
   2. A rewind, which drops the snapshot, still gives `:create-pr? false`.
   3. A new attempt from a failed run gives `:create-pr? false`.
   4. `mf resume <id> --no-pr` and `mf run <spec> --resume <id> --no-pr`, on a run that recorded nothing, give
      `:create-pr? false`. `mf resume <id>` alone gives no `:create-pr?`.
3. Nine mutants of the change each fail these tests:
   1. `kept-options` ignores the snapshot.
   2. `kept-options` turns PRs off for any snapshot without a true value.
   3. `execution-option-fields` never sets `:execution/create-pr?`.
   4. `execution-option-fields` sets it for PRs on too.
   5. The key is not among `persisted-execution-keys`.
   6. `create-context` passes no snapshot.
   7. `pr-creation-disabled?` ignores the record.
   8. `pr-creation-disabled?` ignores the flag.
   9. `resume` does not declare `--no-pr`.
4. The CLI's other resume tests and `main-test` pass with the change: 64 tests, 305 assertions.
5. One check by hand, on an isolated host, with pipelines that run and checkpoint to disk:
   1. A run given `:create-pr? false`: the snapshot read back from disk records the opt-out and holds no
      `:execution/opts`.
   2. A new attempt restored from that snapshot, and a resume from it with no phase results. Both were given
      `:create-pr? true`. Each runs with `:create-pr? false` and saves the record again.
   3. A run given no option: its snapshot records nothing.
6. `bb pre-commit` passes on each commit.

## Known Limits

1. A run checkpointed before this change has no record. Resume it with `--no-pr` to keep it from opening a PR.
2. `mf run <plan> --no-pr` through the plan executor sets the option on a context that executor builds itself. This
   change does not touch that path.

## Deployment Plan

No config change. Checkpoints written before this change stay readable.

## Related Issues/PRs

1. [#3592](https://github.com/miniforge-ai/miniforge/pull/3592) added the work spec.
2. Dogfood run `25565635` (2026-12-28) wrote the first version of this change from that spec, as three DAG tasks. Its
   third task stopped after three review cycles, each with different blocking findings on the tests. These parts were
   changed by hand in review:
   1. The run's single `execution-option-fields` became `kept-options` and `execution-option-fields`. The run had
      deleted the two comments that said why `:acting` is left out. That reason is now in a docstring.
   2. The run's context tests ran four pipelines on an isolated host and wrote checkpoints to disk. The tests here
      build the same contexts in memory (rule 310: a brick's tests stay under 100 ms each). Testing Plan, 5 is that
      check, run once by hand.
   3. The resume tests stub what the other resume tests stub, and no more.
   4. The help line and the docstring of `pr-creation-disabled?` are new.
3. `specs/normative/N2-delta-phase-checkpoint-and-resume.md` §4.

## Checklist

1. [x] `:execution/opts` stays out of the snapshot.
2. [x] A snapshot without the key resumes as it did before.
3. [x] No flag turns PRs on for a run recorded as opening none.
4. [x] The new resume tests stub `run-pipeline` and reach no network.
