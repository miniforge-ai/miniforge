<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): a buffered Claude call reports a --max-turns cut

## Overview

The llm client read a Claude Code `--max-turns` cut only on the streaming
path. A buffered call (no `on-chunk`, as `llm/chat` makes) ran the Claude CLI
without `--output-format`, so the CLI printed plain text: no stop reason, no
turn count, no usage. A cut run read as an ordinary CLI error,
`llm/max-turns-cut?` was false for it, and the implementer could promote the
cut turn's partial files. A buffered Claude call now runs with
`--output-format json` and reads the run's result object, so a cut reports
`:stop-reason "max_turns"` and `:num-turns`, and the implementer refuses it.

## Motivation

The 2026-12-07 PR that taught the client to read the CLI's cut
(`docs/pull-requests/2026-12-07-claude-max-turns-cut-detected-179661647316906.md`)
left this out of scope: "a Claude call without a streaming observer runs
without `--output-format`, so its output has no result frame and no stop
reason". The implement phase streams whenever the run has an event stream;
without one, its implementer turn is a buffered call, and a cut there was
promoted.

Claude Code 2.1.339, run with `-p --output-format json` against a local stub
of the Messages API, writes one JSON line on stdout:

- Cut at `--max-turns 1` (exit 1): `subtype` "error_max_turns",
  `is_error` true, `terminal_reason` "max_turns", `stop_reason` "tool_use",
  `num_turns` 2, `errors` ["Reached maximum number of turns (1)"], no
  `result`. Plain text mode prints `Error: Reached max turns (1)`.
- Answer (exit 0): `result` is the answer text, the same text plain text mode
  prints, with `stop_reason` "end_turn", `usage` and `total_cost_usd`.
- API error (exit 1): `subtype` "success", `is_error` true, `result` is the
  error text ("API Error: 400 ...").

## Changes in Detail

- `llm/protocols/impl/llm_client/cli_args.clj`: `claude-args` passes
  `--output-format json` on a call that is not `:streaming?`, and
  `stream-json` (with `--verbose`) on one that is, as before.
- `llm/resources/llm/backends.edn`: the `:claude` backend declares
  `:buffered-output :jsonl`, as `:codex` does, so `complete-impl` reads the
  buffered output through the Claude stream parser. No backend branch in
  code: `complete-impl` already dispatched on this field.
- `llm/protocols/impl/llm_client/cli_output.clj`:
  - The Claude parser's `result` arm keeps the result's string `errors` as
    `:errors`.
  - `parse-jsonl-output` takes the result frame's text (`:final-content`) as
    the answer when there are no content deltas, as `stream-with-parser` does
    on the streaming path. A result's `:errors` join the error events'
    text, so the cut's message is "Reached maximum number of turns (1)", not
    the raw JSON. An answer that is the CLI's rate-limit notice is a
    rate-limit error, as `streaming-success-response` and `parse-cli-output`
    make it.
- `llm/protocols/impl/llm_client/completion.clj`: `mock-claude-output`, the
  result object a buffered Claude call reads for a given text.
- `llm/interface.clj`: `mock-client` wraps each output in that result
  object, so a mock client's content is the text it was given.

### Callers checked

The buffered Claude callers (`llm/chat` or `llm/complete` without
`on-chunk`) read `:content`, `:success`, `:error` and the token counts:
planner, reviewer, releaser, tester, curator, submission recovery, the
implementer's session turn, the gate's policy-pack judge, the operator's
pattern detector and improvement generator, policy calibration, the TUI,
and the CLI's scan, GitHub web and workflow recommender. The answer is the
result text, which is what plain text mode printed, so their content is
unchanged. The `:stdout` an error carries is passed through for post-mortem
only. The Claude preflight probe builds its own command (already
`--output-format json`) and does not use `claude-args`.

### Behaviour change

- A buffered Claude call's response now carries `:usage`, `:tokens`,
  `:cost-usd`, `:stop-reason` and `:num-turns`. Before, its `:tokens` was 0
  and it had no cost, so token and cost accounting (`agent/budget.clj`) now
  see these calls.
- On a non-zero exit, a buffered Claude call's `[:error :stdout]` holds the
  parsed text that is also its message: the result's `errors`, else its
  `result` text, else the raw output when both are blank. Before, it held
  the CLI's plain-text stdout. The raw JSON line is in `[:error :stdout]`
  only for the exit-0 errors (`empty_success_output`, a rate-limit notice).
- Claude stdout that is not JSON is a parse anomaly; with no answer left,
  the call fails with `empty_success_output` where plain text read it as the
  answer. Claude Code writes the result object on every exit observed.
- A buffered Codex call whose answer is a rate-limit notice is now a
  rate-limit error, as a streamed Codex call already was.

### Design note

Two options were weighed. Routing buffered calls through the streaming
executor without an observer would also report the cut, but it adds the
progress monitor and its stall timeouts to calls that never had them, and
the answer becomes the concatenated deltas instead of the CLI's own result
text. `--output-format json` changes only the wire format: one line, the
same answer text, and the parser the streaming path already uses.

Out of scope: the buffered path does not carry the result's `session_id`,
so a buffered call cannot resume its session from a checkpoint, on main as
here.

### Layering

One stratum: the llm client's CLI wire contract. The agent change is a test
only; the implementer already refuses a response that
`llm/max-turns-cut?` accepts.

## Testing Plan

- `ai.miniforge.llm.claude-buffered-output-test` (new): through
  `create-client` and `llm/chat` with no `on-chunk`, using the 2.1.339
  frames. The call asks for `--output-format json`; a cut reads as
  `max-turns-cut?` with the run's turn count, tokens and error text; an
  answer is the result text with its usage, cost and stop reason; an API
  error and a rate-limit notice are errors. On main the cut is not
  `max-turns-cut?`.
- `ai.miniforge.agent.implementer-test`: the primary-turn and recovery-turn
  max-turns tests also run on the response a buffered Claude client returns
  for the cut frame. On main the implementer promotes the partial files for
  it.
- `ai.miniforge.llm.args-fn-test`: buffered argv starts
  `-p --output-format json`, without `stream-json` or `--verbose`.
- `ai.miniforge.llm.interface-test` and
  `ai.miniforge.cli.web.github-test`: Claude exec-fn doubles return the
  result object.
- All llm, agent and cli-base tests pass; `bb pre-commit` (commit budget,
  `poly check`, clj-kondo, stratum-lint, markdown, precommit and GraalVM
  tests) passes on each commit.

## Deployment Plan

No deployment step. Takes effect on the next run.

## Related Issues/PRs

- Base: main at fb266cc.
- Follows the 2026-12-07 max-turns cut detection PR.

## Checklist

- [x] Regression tests through the client, without `on-chunk`
- [x] Backend flags in data (`:buffered-output`), no backend branch
- [x] Adversarial review and pinned-standards check
