<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(llm): a request can set the model's reasoning effort

## Overview

An LLM request map can carry `:effort` (`:low`, `:medium`, `:high`, ...). The
claude backend passes it as `--effort <level>`, the codex backend as
`-c model_reasoning_effort=<level>`. Other backends ignore it. Without
`:effort`, nothing changes: each CLI keeps its default.

## Motivation

Dogfood run 5 (`work/spec-kanban-thrown-run.spec.edn`, 2026-12-11) failed
its verify phase six times because the policy judge never answered. The
run's model, `claude-sonnet-4-6` (set in `~/.miniforge/config.edn`), spent
its whole output budget thinking on each judge prompt and wrote no answer.
The CLI then asked it to resume, and it thought again, until miniforge
killed the call at 10 minutes.

Timed on one judge prompt (8 rules and a 21 KB file, about 79K characters)
through `claude -p` with miniforge's isolation flags:

1. `claude-sonnet-4-6`, default effort: no answer after 22 minutes.
2. `claude-sonnet-4-6`, `MAX_THINKING_TOKENS=8000`: no answer after 7
   minutes.
3. `claude-sonnet-4-6`, `--effort medium`: 6.4 minutes, 24.8K thinking
   tokens.
4. `claude-sonnet-4-6`, `--effort low`: 50 seconds.
5. `claude-sonnet-5-5` and `claude-opus-5-5`, default effort: 31 and 67
   seconds.

Miniforge had no way to set effort on a call. The next PR uses this one to
make judge calls request low effort.

## Changes

1. `claude-args` (`llm_client/cli_args.clj`) adds `--effort <level>` when the
   request has `:effort`.
2. `codex-args` adds `-c model_reasoning_effort=<level>` when the request has
   `:effort`. Codex accepts `low` and rejects an unknown level.
3. The `complete` docstring in `llm/interface.clj` lists `:effort`.

## Testing Plan

1. `claude-args-effort-test` and `codex-args-effort-test`: `:effort :low`
   produces the flag with `low`; no `:effort`, no flag.
2. `args-fn-test`, `codex-network-access-test` and `interface-test` pass:
   113 tests, 548 assertions.
3. By hand: `codex exec -c model_reasoning_effort=low` answers, and
   `model_reasoning_effort=bogus` exits with an error.

## Deployment

None. No caller sets `:effort` yet.

## Related

1. Next: the semantic analyzer's judge calls set `:effort` from
   `limits.edn`.
2. Run 5's other finding, `context_read` dropping a file's first line, is
   fixed by #2786 and #2787.
