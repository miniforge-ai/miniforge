<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): report unparseable CLI stream lines instead of dropping them

## Overview

The Claude and Codex stream parsers turned any parse exception into `nil`.
The stream accumulator skips `nil`, so the line vanished with no log and no
trace on the response. Each parser now returns a `:fault` anomaly for such a
line. The streaming call counts these anomalies, logs one warning, and
reports them on the response as `:stream-parse-anomalies`.

## Motivation

Issue 2037 (and its six duplicates) asked to split `llm_client.clj` and to
make the two parsers return anomalies on parse failure. The split landed in
PR 2279; every `llm_client` namespace now has at most three layers. The
parser criterion was still open.

A dropped line can matter. If the CLI's final `result` line fails to parse,
the run loses its usage and cost, and nothing records why.

## Changes in Detail

1. `cli-output/stream-parse-anomaly` builds the anomaly: backend, error
   message, line length, and a preview of the line's first characters.
   The message comes from the `llm` message catalog.
2. `parse-claude-stream-line` and `parse-codex-stream-line` return that
   anomaly from their catch. Blank lines and ignored events still return
   `nil`. The catches now use `try+`, per rule 211 for an edited catch site.
   `catch Error` rethrows, and `catch Object` covers everything else,
   `ex-info` included. Under `try+`, `catch Exception` would miss an
   `ex-info`; a JVM check confirmed this.
3. `cli-output/record-parse-anomaly` counts every anomaly and keeps the first
   few. The cap stops a CLI that writes only bad lines from growing memory.
   A kept sample drops `:anomaly/at`. A `java.time.Instant` prints as
   `#object[...]`, and the CLI's EDN log reader drops a line it cannot read.
4. `handle-streaming` collects the anomalies through its observed parser.
   `cli-output/log-parse-anomalies!` logs `:agent/stream-parse-anomalies`
   once, as soon as the stream ends. That is before the empty-stream
   fallback call, so a fallback that throws cannot lose the warning. The
   success and error responses carry `:stream-parse-anomalies`
   (`{:count n :samples [...]}`) when any line failed. A clean stream adds
   no key.
5. The preview length (200) and sample cap (5) live in
   `llm/client-defaults.edn` under `:stream`, per rule 006.

Liveness is unchanged. The stream reader resets its idle clock on every
line, parsed or not. The progress monitor still sees only parsed events.

The non-streaming fallback response does not carry the report. The warning,
logged before the fallback runs, still records the anomalies in that case.

## Testing Plan

New `stream_parse_anomaly_test.clj`:

1. Both parsers return a `:fault` anomaly for a non-JSON line, with backend,
   length and preview. Blank lines still return `nil`.
2. The preview keeps only the configured number of characters.
3. `record-parse-anomaly` counts all anomalies and keeps the first few.
4. `stream-with-parser` adds no content and fires no chunk for an anomaly.
5. A Codex stream with a bad line between valid ones succeeds. Its content
   and token count are intact, and it reports one anomaly. A clean stream
   carries no report.
6. The report reads back from `pr-str` as EDN.
7. A stream of only bad lines falls back to a second call. When that call
   throws, the warning has already been logged.

Mutation checks: with the Codex catch reverted to `nil`, ten assertions
fail. Keeping `:anomaly/at` fails the EDN read-back. Dropping the early
log fails the fallback test. Run locally under the shared JVM lock:
`stream-parse-anomaly-test`, `codex-native-events-test`, `interface-test`,
`unknown-cost-test`: 85 tests, 488 assertions, 0 failures.

## Deployment Plan

No migration. Callers that ignore unknown response keys are unaffected.

## Related Issues/PRs

1. Closes issue 2037. Its duplicates are issues 2017, 1984, 1925, 1901,
   1855 and 1793.
2. PR 2279 split `llm_client.clj` into thirteen namespaces.

## Checklist

- [x] Parsers return anomalies, not `nil`, for unparseable lines
- [x] Streaming responses report the anomalies; a clean stream is unchanged
- [x] Limits in config, message in the catalog
- [x] Tests, including a mutation check
