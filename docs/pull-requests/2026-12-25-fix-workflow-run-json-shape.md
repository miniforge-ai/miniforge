<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): give workflow run --output json a fixed document

## Overview

`mf workflow run --output json` printed the whole run context. It now prints one document with fixed keys, the
result document. A run that throws prints the N5 §8.4.4 error document. `workflow run` also accepts `--json`, the
same as `-o json` (N5.CLI.3), and its `--help` says that `--json` prints one document with stable keys while
`-o edn`, the whole context, is for debugging and not stable.

This is a breaking change to the JSON output. No spec defined the old shape, and nothing in the repo parses it:
its only readers were this base's own tests (`json_output_test`, `display_output_test`, `display_test`). Archived
specs and docs mention `--output json` but define no keys.

## Motivation

1. The old output was the run's execution context passed through `json-encodable`, which turned every value
   cheshire cannot encode (the event-stream atom, the logger fn, the compiled FSM's fns) into its string. Its keys
   followed the context's internals, it carried host paths, and a caller had no stable field to read.
2. N5 §8.4.3 makes `--json` output a wire contract: stable keys, and codes, enum values, identifiers, numbers and
   timestamps that do not vary by locale.
3. N5 §8.4.4 requires errors as `{"error": {"code", "message", "details"}}`. The old error output was
   `{"status": "error", "error": <message>, "data": <ex-data>}`.
4. N5.CLI.3 requires `--json` on every command. This PR adds it to `workflow run` only.

## Changes in Detail

1. `display_result_document.clj` (new):
   1. `result-document`: every key is present; a value the run did not record is null or an empty list.
      1. `workflow/id`, `workflow/version`: from `:execution/workflow-id` and `:execution/workflow-version`.
      2. `execution/id`, `execution/status`: the run's uuid, and its status keyword's name.
      3. `execution/started-at`, `execution/ended-at`: ISO-8601. A context holds epoch millis (`context.clj`) or an
         Instant (`runner_preparation.clj`); both are converted.
      4. `execution/phases`: `{phase, outcome, duration-ms}` for each phase, from `extract-phase-summaries`.
      5. `execution/failed-task-ids`, `execution/pr-urls`: from `extract-failed-tasks` and `extract-pr-urls`.
      6. `execution/metrics`: `{tokens, cost-usd, duration-ms, tokens-unavailable, cost-unavailable}`, from
         `run-metrics`, or null.
      7. `execution/errors`: `{code, message}` for each entry. The writers I read build entries as
         `{:type <keyword> :message <text> …}` (`make-execution-error` and most others); a few put a string, and
         some may put a Throwable. The code is the `:type` keyword's text. An entry with no keyword `:type`, a
         string or a Throwable, has no stable code of its own, so its code is `"unclassified"`: a caller can branch
         on "another error" without matching its text.
   2. `error-document`: the code is `anomaly-code`, the text of the anomaly's `:anomaly/subtype`, else its legacy
      `:anomaly/category`, else its canonical `:anomaly/type`, namespace kept, because `:anomalies/timeout` and
      `:anomalies.llm/timeout` are different codes. The runner throws both legacy and canonical anomalies, for
      example a canonical `:unavailable` when the checkpoint root cannot be prepared. A throw that is not an
      anomaly is `"unclassified"`. The message is the anomaly's `:anomaly/message`, else the exception's. The details
      are the
      rest of `ex-data` as plain JSON values: keywords as text, uuids and Instants as strings.
2. `display_print.clj`: `print-result` prints `result-document` for `:json`; `json-encodable` is removed.
   `print-error-document` prints `error-document`. `display.clj` re-exports it.
3. `workflow_runner.clj`: `run-workflow!`'s catch prints the error document for `:json`.
4. `main.clj` and `help/flag_specs.clj`: `--json` gives `:output :json`. Without it, `-o` and its `:pretty`
   default are as before.
5. `help/usage.clj` and `help/registry.clj`: a registry entry may have `:notes-key`, printed after the flag table.
   `workflow run`'s notes say `--json` prints one JSON document with stable keys, so it does not stream (N5
   §8.4.1), and that `-o edn` is for debugging and not stable. The group listing keeps the one-line summary.
6. `CHANGELOG.md`: the change under Unreleased, Changed.

## Testing Plan

1. JVM, `bases/cli`:
   1. `display_result_document_test` (new): a result shaped like a run's context, with millis and an Instant, an
      atom, a fn and a host path, gives every key with plain values and none of the handles or the path; an empty
      result has every key. An anomaly's error document has its namespaced code, message and details as text. A
      canonical anomaly thrown with `throw+`, as the runner throws one, has its subtype or else its type as the
      code. A plain `ex-info` and a `RuntimeException` are `"unclassified"`.
   2. `json_output_test`: a throw prints one document whose only key is `error`, with code
      `"anomalies/not-found"`, its message and `details.workflow-id`; a cleanup throw is `"unclassified"` with
      empty details. Success, failure and quiet runs still print one document.
   3. `display_output_test`: `:json` prints the document, not the context's other keys or handles.
   4. `main_parse_errors_test`: `workflow run wf --json` reaches the runner as `:output :json`; `-o edn` and no
      flag are as before.
   5. `help_test`: `workflow run --help` ends with the notes.
   6. Results: those namespaces with `display_test`, `display_cost_test`, `execution_test`,
      `store_lifecycle_test`, `thrown_run_spec_test`, `help/registry_test`, `main_exit_code_test` and `main_test`
      (13 namespaces): 157 tests, 519 assertions, no failure. The new and changed tests take under 26 ms each,
      warm.
2. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

## Deployment Plan

No configuration change. A script that reads `mf workflow run -o json` output must read the keys above. One that
needs the whole context can use `-o edn`, which is unchanged and not a stable format.

### Known Limits

1. N5 §8.4.3 says `error.message` comes from the catalog. The error document's message is the throw site's
   anomaly message, and not every throw site takes it from a catalog. The same holds for each `execution/errors`
   entry's message.
2. Other commands do not accept `--json` yet (N5.CLI.3).

## Related Issues/PRs

1. N5 §8.4.1, §8.4.3, §8.4.4 and N5.CLI.3 (`specs/normative/N5-cli-tui-api.md`) define the contract this follows.

## Checklist

- [x] One JSON document on stdout, for a result and for a throw
- [x] Error document in N5 §8.4.4's shape
- [x] `--json` on `workflow run`
- [x] `--help` says which output is stable
- [x] Help text from the message catalog
- [x] Breaking change stated here and in the CHANGELOG
- [ ] Every Copilot finding fixed or answered
