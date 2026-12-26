<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a spec sets how long the load check may take

**Branch:** `fix/spec-load-timeout`
**Base:** `main`

## Overview

A spec can set `:spec/load-timeout-ms`, the time limit of the load gate's check.
Without it the limit is ten minutes, as before.

## Motivation

The load check starts the JVM twice: `clojure -Spath`, then the load. Its limit
covers the whole command. On a host that queues JVM starts, both starts wait, and
ten minutes can pass before anything is loaded. The gate then fails whatever the
implementer wrote.

This happened in a dogfood run of #3059 on 2026-12-25. The queue was about thirty
minutes long, and the load check timed out on the first two of three implement
attempts. Verify has had a setting for the same case, `:spec/test-timeout-ms`.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/load/execution.clj` | `check-load` reads `:spec/load-timeout-ms` from the run's input, and otherwise takes the limit in `load.edn`. |
| `config/gate/load.edn` | The comment says what the limit covers and names the setting. |
| `workflow/dag_sub_workflow.clj` | Each task of a DAG gets the spec's value, as it gets the test deadline. |

The value replaces the limit everywhere the check uses it: for the command, for the
JVM that loads the namespaces, and in the message of a timeout.

## Known limits

A namespace that never finishes loading runs until the spec's limit, so a long
limit also delays that failure. The default does not change.

## Testing Plan

1. `load_test`: with the setting, the executor and the JVM's program get that limit,
   and the timeout message names it. The existing case covers the default.
2. `dag_orchestrator_test`: a task's input has the spec's value.
3. Under Babashka these pass: the load gate's three test namespaces (8 tests, 54
   assertions) and `dag_orchestrator_test` (37 tests, 123 assertions). CI runs them
   on the JVM.
4. Six breakages each fail a test: the setting ignored, the default kept for the
   command, the JVM or the message, no default, and tasks that do not get the value.
5. The next dogfood run of #3059 uses the setting.

## Deployment Plan

None.

## Related Issues/PRs

1. #2690 added the load gate.
2. #3059 is the issue whose dogfood run hit this.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
