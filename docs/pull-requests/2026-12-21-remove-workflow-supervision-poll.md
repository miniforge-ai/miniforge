<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): remove the per-phase supervision poll

## Overview

Before each phase step, the workflow runner built a supervision state and ran
each supervisor whose check interval had passed; a `:halt` result failed the
run.
The only supervisor the code could create is the progress monitor, and that
check has never been able to halt. This change removes the poll, the
supervision runtime the context carried for it, and the project tests that
read that runtime. Nothing requires `workflow.monitoring` afterwards. The
next change deletes it with its tests; the removal is split in two so each PR
stays under the 600-line PR budget, as the maintainer directed, and the second
PR opens as soon as this one merges.

## Motivation

The progress monitor cannot return `:halt`:

- `ProgressMonitorMetaAgent` stores `(atom (llm/create-progress-monitor ...))`,
  but `llm/create-progress-monitor` already returns an atom. `check-timeout`
  dereferences once, reads a nil `:started-at`, and throws on the subtraction.
- `meta-coordinator/check-all-agents` catches every exception from a check and
  returns a `:warning`, so the throw never becomes a halt.
- Its inputs had no production writer. The context started
  `:execution/streaming-activity` empty and `:execution/files-written` as an
  empty set, and `clear-transient-state` reset the activity after each phase.
  Nothing else set either key.
- `create-supervisors` accepted only `:progress-monitor`, so no workflow could
  configure a supervisor that works.

The runner discarded every result but `:halt`, so the warnings went nowhere.
Agent sessions keep their own progress monitor (`components/llm`), and the
reviewer keeps its time ceiling; neither depends on this poll.

## Changes in detail

- `runner_iteration.clj`: `execute-supervised` becomes `execute-cancellable`,
  which runs the phase step under the run's cancel signal and nothing else.
  `execute-single-iteration` drops its `iteration` argument, which only the
  supervision state used.
- `runner_loop.clj`: calls `execute-single-iteration` without the iteration.
- `runner_phase_step.clj`: no longer clears `:execution/streaming-activity`
  after the phase.
- `context.clj`: `create-context` and `restore-context` no longer add
  `:execution/supervision-runtime`, `:execution/meta-coordinator`,
  `:execution/streaming-activity` or `:execution/files-written`. The docstring
  drops the supervision section and the files-written entry.
- Tests that stubbed the supervision check now stub the phase step, and calls
  drop the iteration argument. The test that a supervision halt fails the run
  is removed with the halt path.
- `projects/miniforge/integration/.../workflow/meta_agent_test.clj` loses the
  six of its ten tests that read `:execution/meta-coordinator`,
  `:execution/streaming-activity` or `:execution/files-written` from the run
  result, with the helpers only they used. The other four pass unchanged.
- `projects/miniforge/e2e/.../workflow/meta_agent_e2e_test.clj` is deleted.
  Two of its four tests read `:execution/meta-coordinator`; a third reads it
  behind `when-let`, so its meta-agent assertions would be skipped. The
  remaining assertions check that a real-backend run ends, under a comment that
  meta-agent monitoring prevents hangs. CI does not run e2e tests
  (`tasks/test_runner.clj` leaves `projects/miniforge/e2e` out), so the file
  would only fail when run by hand.

### Behavior changes to note

- A run no longer emits `:meta-loop/halt-requested`; the poll was its only
  publisher, and it never fired.
- `:anomalies.workflow/halted-by-supervision` is no longer produced.
- The four context keys above are gone from new and restored contexts.
  Checkpoints never stored them.

## Testing plan

- The workflow component's full test suite passes.
- `cancel-reaches-llm-test` in `projects/miniforge` passes: a stop still
  reaches an LLM call in flight through `execute-cancellable`.
- `bb test:integration` passes, including the four remaining
  `meta-agent-test` tests.

## Deployment plan

No migration. A resumed run builds its context without the removed keys.

## Related work

The next change deletes `workflow.monitoring`, its tests and its
`:supervision/unsupported-supervisor` message; the other `:supervision/*`
messages belong to the workflow supervision FSM, which stays. It also deletes
the rest of `meta_agent_test`, whose four remaining tests assert a completed
run's response chain, FSM state, metrics and artifacts. `runner_test` already
asserts the FSM state and metrics; the next change adds the other two to its
completion test, and points the integration README at `bb test:integration`. Later changes
remove the pieces outside the workflow component that only the poll used: the
`:workflow/meta-agents` schema entry, the `meta-loop-halt-requested` event
constructor, and the agent component's coordinator, progress-monitor agent and
their tests and docs.

## Checklist

- [x] No commented-out tests
- [x] Removed behavior's tests removed with it
- [x] Docs updated (context docstring)
- [x] Focused PR
