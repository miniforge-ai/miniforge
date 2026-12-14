<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): Codex gets a role's system prompt in a setting it knows

## Overview

Every Codex call with a system prompt fails on Codex CLI 0.177.3. Miniforge passed the
prompt as `-c system_prompt=…`, and that CLI exits on a setting it does not know. The
prompt now goes in `developer_instructions`.

## Motivation

Codex 0.177.3 answers such a call before it contacts a model:

```text
Error: unknown configuration field `system_prompt` for -c/--config.
```

Every agent role sends a system prompt, so no role can run on that CLI. I found no Codex
setting of that name. An older CLI that accepted it would have run without the role's
instructions, but I had none to test with.

## Changes in Detail

1. `cli_args.clj`, `codex-args`: the system prompt goes in
   `-c developer_instructions=<text>`. Codex sends it as a developer message, after its
   own instructions and before the prompt.
2. `args_fn_test.clj`: the test for the old setting now checks the new one, its quoting,
   and that a call without a system prompt sends none.

### Decisions

1. `model_instructions_file` would take a file of any length, but it replaces Codex's own
   instructions, which tell the model how to use its tools.

## Testing Plan

1. Miniforge's own client started the real Codex 0.177.3 CLI against a fake model on this
   machine:
   1. A system prompt of 192,100 bytes arrived byte for byte in the developer message. It
      held quotes, backslashes, newlines and non-ASCII text. The call succeeded.
   2. Before this change the same call failed with the error above.
2. The argument tests pass: 36 tests, 129 assertions.

## Known Limits

1. Linux starts no program with a single argument over 128 KiB, so a longer system prompt
   still stops Codex there, as it did before. Codex has no setting that reads developer
   instructions from a file.

## Related Issues/PRs

1. Found while working on [issue 2969](https://github.com/miniforge-ai/miniforge/issues/2969).
2. PR 2616 moved Claude's system prompt to a file for the same limit.

## Checklist

- [x] Tests added.
- [x] Checked against the real CLI.
