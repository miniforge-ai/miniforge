<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the implementer refuses a turn the CLI cut at --max-turns

## Overview

The implementer has a guard that refuses to promote the files on disk when
the Claude CLI ends a turn at its `--max-turns` budget. That guard never
fires with the Claude Code version the dogfood loop runs (2.1.337), so a cut
turn's partial or unchanged work is promoted as a finished implement. Now the
llm client reads the CLI's cut as `:stop-reason "max_turns"`, the llm
interface exposes `max-turns-cut?`, and the implementer's two guards (primary
turn and submission-recovery turn) use it.

## Motivation

The guard required `{:success true :stop-reason "max_turns"}`, the shape of
older CLIs, which exited 0 on the cut. Claude Code 2.1.337 exits 1 and writes
this result frame (from a `--max-turns 1` probe; the dogfood dumps show the
same shape with `num_turns` 41):

```json
{"type":"result","subtype":"error_max_turns","is_error":true,
 "terminal_reason":"max_turns","stop_reason":"tool_use","num_turns":2,
 "errors":["Reached maximum number of turns (1)"],"result":null}
```

The stream parser kept only `stop_reason`, so the client returned
`{:success false :stop-reason "tool_use"}`. With `:success false` the guard
was false, and the container-promotion precedence promoted the files the
agent had written before the cut.

The Linux dogfood loop's stream dumps from 2026-12-06 and 2026-12-07 hold
eight such frames. In run 35 (meta-agent-repair-loop-intervention on
ffee523), four of eight Claude sessions were cut at 40 turns; the run log
records four `:stop-reason "tool_use"` turns, no
`implementer/llm-max-turns-exceeded` warning, and seven
`implementer/file-artifact-fallback` promotions. One cut redo made no
changes, so the task's verify re-ran the same commit for another round.

## Changes in Detail

- `llm/protocols/impl/llm_client/responses.clj`: `max-turns-stop-reason`
  ("max_turns"), and `max-turns-cut?`: the stop reason is "max_turns" and the
  error carries no adaptive-timeout envelope. A run the client cut keeps its
  timeout routing.
- `llm/protocols/impl/llm_client/cli_output.clj`: `result-stop-reason` reads
  a result frame's `terminal_reason` "max_turns" or subtype
  "error_max_turns" as the max-turns stop reason; otherwise the frame's
  `stop_reason` stands, as before.
- `llm/interface.clj`: `max-turns-cut?` (API surface class 1, in-process
  Clojure), forwarding to `responses`.
- `agent/implementer.clj`: `cut-by-max-turns?` and the recovery turn's
  `recovery-cut?` call `llm/max-turns-cut?` instead of requiring a successful
  response. The cut's error message is the max-turns message rather than the
  failed CLI call's stderr or streamed text, which stay in `:data`. The
  branch's `:stop-reason "max_turns"` data entry is dropped; the normalized
  response already carries it.

Dependency direction, no upward edges:
`agent.implementer -> llm.interface -> llm...responses <- llm...cli-output`.

### Behaviour change

A cut implement turn is now a failed agent result. The implement phase
retries it within its iteration budget (`:iterations 8`), and the retry
resumes the same Claude session from `.miniforge/session-id` with the files
still on disk. Before, the partial work went to verify. This is the
behaviour the guard was written for; it had stopped happening when the CLI
changed.

### Design note

The smaller change, dropping `llm/success?` from the implementer's guard,
does nothing on its own: the parser never reported "max_turns" for a cut.
Reading the frame in the parser and exposing one predicate keeps the
knowledge of the CLI's cut in the llm component, which owns the response
shape, instead of in each role that checks for it.

### Layering

Two strata of one concern: the llm response contract and the implementer role
that consumes it. Split, the llm half would change no behaviour until the
agent half landed.

## Testing Plan

- `ai.miniforge.llm.interface-test`: the 2.1.x result frame parses to
  `:stop-reason "max_turns"`, each marker alone does too, and a frame with
  neither keeps its `stop_reason`; `max-turns-cut?` for both CLI shapes, an
  ordinary stop, and a client-cut run.
- `ai.miniforge.agent.implementer-test`: the primary-turn and recovery-turn
  max-turns tests run for both the exit-0 and the exit-1 response shapes. On
  main the exit-1 cases promote the partial files.
- stratum-lint and clj-kondo clean on every changed file.

## Deployment Plan

No deployment step. Takes effect on the next run.

## Related Issues/PRs

- Base: main at ffee523.
- Found by the Linux dogfood loop, run 35.

## Checklist

- [x] Regression tests for the current CLI shape
- [x] Adversarial review and pinned-standards check
