<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): read a buffered Codex call's output as JSONL events

## Overview

Codex always runs as `codex exec --json`, so its output is JSONL events
even on the buffered (non-streaming) path. That path read the output as
plain text. A buffered Codex call returned the raw event stream as its
answer and reported 0 tokens. It now folds the lines through the Codex
stream parser, as the streaming path does. The answer is the agent's
text, the usage is the one the turn reports, and native tool items are
listed as tools called.

## Motivation

Found while covering the non-streaming path for the issue 2378
qualification. One real buffered call on main (Codex CLI 0.144.6,
prompt `Reply with exactly OK`) returned this:

- `:content` was the four JSONL lines (`thread.started` through
  `turn.completed`), not `OK`.
- `:tokens 0`, although `turn.completed` reported 13,856 input and 5
  output tokens.

Helper roles make buffered calls through `llm/chat` and `llm/complete`.
These include the implement curator's report and the rules judge. On
Codex they received the event stream instead of the model's answer.

## Changes in Detail

1. `llm/backends.edn`: the Codex entry declares `:buffered-output :jsonl`.
   This is data on the backend, so the code does not branch on the
   backend's name.
2. `cli-output/parse-jsonl-output` handles each outcome:
   - The answer is the text of the agent's content deltas, excluding tool,
     tool-result, heartbeat and error events. The Codex parser now marks
     `turn.failed` and top-level `error` events `:error? true`. An error
     notification followed by an answer leaves the answer intact.
   - The usage keeps only numeric counts, so a `nil` count cannot throw.
     Usage without both input and output counts, or none at all, is
     marked `:usage-unavailable? true`.
   - The last `:stop-reason` and the turn count are kept, so a truncated
     turn still reads as truncated to the implementer.
   - `:tools-called` lists the native tool items.
   - A non-zero exit is an error carrying the error text, else the answer
     text, else the raw output. Error text with no answer is an error on
     exit 0 too.
   - No answer is the empty-output error, keeping the raw output.
   - An error keeps the usage its events reported.
   - Lines the parser cannot read are reported, bounded, as
     `:stream-parse-anomalies`, and `complete-impl` logs them once, as
     the streaming path does.
3. `completion/complete-impl` uses it for a backend with
   `:buffered-output :jsonl` and keeps `parse-cli-output` for the rest.

## Testing Plan

1. `codex_buffered_output_test.clj`:
   - The captured output gives `OK` and 13,861 tokens.
   - A tool item becomes a tool call, not answer text.
   - A failed turn is an error with its message.
   - Output with no answer is the empty-output error.
   - The stop reason and turn count are kept.
   - An error notification stays out of the answer; an error with no
     answer is an error.
   - A `nil` count does not throw, and partial or missing usage is marked.
   - An unreadable line is counted on the response and logged.
   - A non-zero exit with no output and no `:err` (a custom `:exec-fn`)
     is a `cli_error` response, not a NullPointerException.
2. Mutation checks: routing Codex back to `parse-cli-output` fails 7
   assertions. Folding error text into the answer, keeping non-numeric
   counts, dropping the stop reason, or passing `nil` to `error-response`
   each fails its test.
3. All llm test namespaces under the shared JVM lock: 0 failures.
   `llm/mock-client` uses the Claude backend, so other components' mocks
   are unaffected.

## Deployment Plan

None.

## Related Issues/PRs

1. Refs #2378 (non-streaming path).

## Checklist

- [x] Buffered Codex answer is the agent's text
- [x] Buffered Codex usage and tools are kept
- [x] Plain-text backends unchanged
