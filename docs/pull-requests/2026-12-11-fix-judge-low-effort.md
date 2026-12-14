<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(semantic-analyzer): judge calls request low reasoning effort

## Overview

Every policy-judge call now sets `:effort` on its LLM request, from
`:judge-effort` in `config/semantic-analyzer/limits.edn` (default `:low`).
Builds on #2791, which lets a request carry `:effort`.

## Motivation

Dogfood run 5 (`work/spec-kanban-thrown-run.spec.edn`, 2026-12-11) ran for
four hours and failed with "Exceeded 5 redirects". Each of its six verify
rounds failed `:policy-verify` because the judge never answered.
The judge fails closed, so an unjudged file blocks, and the run sent the
implementer back each time with nothing it could fix.

The run's model, `claude-sonnet-4-6`, spent its whole output budget thinking
on every judge prompt. The CLI then asked it to resume, and it thought again,
until miniforge killed the call at 10 minutes. On one of the run's judge
prompts (8 rules and a 21 KB file), `claude-sonnet-4-6` gave no answer in 22
minutes at its default effort, took 6.4 minutes at medium, and answered in
50 seconds at low.

A judge answers one classification question per file. It does not need a
backend's default effort, and at that default a model can fail to answer at
all.

## Changes

1. `limits.edn` adds `:judge-effort :low`, and `limits.clj` reads it as
   `judge-effort`.
2. `judge-call` (`judge.clj`) adds `:effort limits/judge-effort` to the
   request, so single-rule and batched judge calls both carry it.

## Testing Plan

1. `judge-calls-request-the-configured-effort-test`: `analyze-file` and
   `analyze-file-batched` both send `:effort :low`.
2. All six semantic-analyzer test namespaces pass on the tree merged with
   `main`: 32 tests, 165 assertions.
3. By hand: the judge prompt above, sent through `claude -p` with
   miniforge's isolation flags and `--effort low`, answered in 50 seconds.
4. By hand: `analyze-rules-on-files` with a real `claude-sonnet-4-6` client,
   on run 5's version of `workflow_runner.clj` and the 8 blocking rules of the
   verify phase. One call, sent with `:effort :low`, answered in 62 seconds
   with 6 findings and no judge failure.

## Deployment

The claude and codex backends pass the effort to their CLI; other backends
ignore it. An operator who wants a more thorough judge can raise
`:judge-effort`, at the cost of time against the 20-minute judge deadline.

## Related

1. Depends on #2791, `feat(llm): a request can set the model's reasoning
   effort` (merged).
2. Run 5's other finding, `context_read` dropping a file's first line, is
   fixed by #2786 and #2787.
