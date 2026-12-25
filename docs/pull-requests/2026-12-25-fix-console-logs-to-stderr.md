<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(logging): print console logs on stderr from every thread

## Overview

The logging component's two default console outputs, `:edn` (`default-output-fn`) and `:human`
(`human-output-fn`), now print on stderr. Each binds `*out*` to `*err*` itself, so a line logged from a thread that
conveys no bindings, such as a raw `Thread`, goes to stderr too. N5 §8.1 point 4 requires structured logs on stderr
and results on stdout.

## Motivation

Both outputs printed with `println`, to whatever `*out*` was on the logging thread. The CLI points `*out*` at
`*err*` while a `--output json` run executes, and Clojure's `future` and agents convey that binding, so a DAG task's
log lines reached stderr. A raw `Thread`, a `ScheduledExecutor` or a `ThreadFactory` conveys nothing: on those
threads `*out*` is its root binding, stdout. Two module-level loggers log from such threads,
`agent/stream_watchdog.clj` (its own daemon `Thread`) and `llm/network_monitor.clj` (a worker `Thread`), and the
logging component's default output functions printed those lines on stdout, where `--output json` expects one JSON
document and nothing else. That was found by reading the code, not by seeing a broken document.

## Changes in Detail

1. `logging/core.clj`: `default-output-fn` and `human-output-fn` print inside `(binding [*out* *err*] …)`, as
   `sinks/stderr-sink` already did. The `create-logger` example comment says "stderr logger".
2. `logging/sinks.clj` is unchanged. `stdout-sink` stays: a sink config can select it by `:stdout`
   (`create-sinks-from-config`), and a caller that picks it asks for stdout. The event-stream component's own
   console `stdout-sink` is unchanged for the same reason.
3. `redaction_test.clj`: the two tests that read the default EDN output now read `*err*`, through `err-str`, and
   `stdout-writes-no-secret-test` is renamed `test-the-console-writes-no-secret`. Its `stdout-sink` case still reads
   stdout.

## Testing Plan

1. JVM, new `console_output_test`:
   1. A log line from a raw `Thread` with no `*out*` binding, for `:edn` and `:human`, is on `*err*` and nothing is
      on `*out*`. The test points the root bindings of `*out*` and `*err*` at writers of its own only while it
      starts the thread and joins it, waiting at most `thread-join-timeout-ms` (5 s), and restores them in `finally`.
   2. On a thread that binds `*out*`, the line is on `*err*` and nothing is on `*out*`.
2. Mutant: with both bindings removed, 9 assertions fail: the raw-thread and bound tests for both outputs, and the
   redaction test's EDN case.
3. Every test namespace in bases, components and development that reads or binds `*err*`, with the logging tests
   (56 namespaces): 506 tests, 2224 assertions, no failure. The new tests take under 2 ms each, warm.
4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

## Deployment Plan

No configuration change. Console log lines from every command now go to stderr. A script that read log lines from
a command's stdout must read stderr instead. A sink config that selects `:stdout` still prints there.

## Related Issues/PRs

1. N5 §8.1 point 4 (`specs/normative/N5-cli-tui-api.md`).
2. The `--output json` document PR (`fix/workflow-run-json-shape`) makes stdout one document; this keeps log lines
   from other threads out of it.

## Checklist

- [x] A raw `Thread`'s log line is on stderr, for both default outputs
- [x] `stdout-sink` kept for callers that select it
- [x] Tests that read the default output read stderr
- [ ] Every Copilot finding fixed or answered
