<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): a Codex system prompt too long for one argument goes in the prompt

## Overview

On Linux, no Codex call with a system prompt over 128 KiB could start. The
review phase sends one, so no run on a Linux host with the Codex backend got
past review. Such a system prompt now goes at the head of the prompt, as a
system message.

## Motivation

Dogfood run `96ba417e` (2026-12-27) ran on a Linux host with Codex CLI
0.177.3. Implement and verify passed. The reviewer never started:

```text
Cannot run program "setsid" (in directory "…/worktrees/task-8786849b"):
Exec failed, error: 7 (Argument list too long)
```

`codex-args` carries the system prompt in one argument,
`-c developer_instructions=<json>`. Linux starts no program with a single
argument over 128 KiB (`MAX_ARG_STRLEN`). macOS limits only the whole
command, so the same call works there.

The first review attempt hid the cause. It reported
`Review not approved (decision=nil)`, and only the retry reported the error
above.

`docs/pull-requests/2026-12-14-fix-codex-system-prompt.md` lists this under
Known Limits. The Claude backend avoids it with `--system-prompt-file`.

## Changes in Detail

1. `system_prompt_overflow.clj` is a new namespace:
   1. `arg-cap-bytes` holds the longest single argument each OS allows, by
      `os.name`. It has one entry, for Linux.
   2. `prompt-delivery?` is true when the backend declares
      `:system-prompt-overflow :prompt` and one of its arguments is over the
      cap.
   3. `in-prompt` moves the system prompt to the head of the prompt, as a
      system message, and removes `:system`.
   4. `within-arg-cap` applies `in-prompt` when `prompt-delivery?` holds on
      this host.
2. `system_prompt.clj`: `call-with-system-prompt` passes a request it sends
   by no file through `within-arg-cap`. The file branch is unchanged.
3. `backends.edn`: the `:codex` backend declares
   `:system-prompt-overflow :prompt`.
4. `cli_args.clj` and `llm_client.clj`: two docstrings say what now reaches
   them.
5. `system_prompt_overflow_test.clj`: six new tests.

A system prompt that fits one argument still goes in
`developer_instructions`, on every OS. On macOS and Windows nothing changes.

### Decisions

1. `model_instructions_file` takes a file of any length. It replaces Codex's
   own instructions, which tell the model how to use its tools. The
   2026-12-14 PR rejected it for that reason.
2. A Codex profile file under `CODEX_HOME` could hold
   `developer_instructions`. It writes into the operator's Codex home on
   every call, and `--ignore-user-config` may skip it. I did not try it.
3. The cap is a kernel constant, not a value an operator tunes. It is a
   named `def`, not a config key.
4. The new code has its own namespace. Inside `system_prompt.clj` it made a
   fourth layer, and stratum-lint allows three.

## Testing Plan

1. `system_prompt_overflow_test.clj` pins these, for `complete` and
   `complete-stream`:
   1. On Linux, a 140,000-byte system prompt leads stdin, and no argument is
      over the cap.
   2. On Linux, a short system prompt stays in `developer_instructions`.
   3. On an OS with no cap, the long system prompt stays in
      `developer_instructions`.
   4. A prompt under the cap in characters and over it in UTF-8 bytes counts
      as over.
2. The three namespaces `system-prompt-overflow-test`, `system-prompt-test`
   and `args-fn-test` pass: 44 tests, 175 assertions.
3. The tests set the host's cap with `with-redefs`, so they give the same
   result on every OS.

## Known Limits

1. Over the cap, Codex receives the instructions as prompt text, not as a
   developer message.
2. A client that runs the CLI in a task capsule keeps the system prompt in
   argv. The capsule is Linux, so a long system prompt still stops Codex
   there.
3. Windows limits the whole command to 32,767 characters. This change
   does not handle that limit.
4. The review phase's first attempt still reports `decision=nil` when the
   reviewer cannot start. That is a separate fault.

## Deployment Plan

No deployment steps. The change takes effect with the next run.

## Related Issues/PRs

1. `docs/pull-requests/2026-12-14-fix-codex-system-prompt.md` moved the
   system prompt to `developer_instructions` and recorded this limit.
2. [#3585](https://github.com/miniforge-ai/miniforge/pull/3585) holds the
   spec the failing run was working on.

## Checklist

1. New behaviour has tests.
2. No behaviour changes on macOS or Windows.
3. Each statement about the code was checked against this branch.
