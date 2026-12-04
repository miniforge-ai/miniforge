<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): give the Claude CLI its system prompt in a file

## Overview

The Claude backend passed the system prompt as one argv string,
`--system-prompt <text>`. Linux refuses to start a program when any one
argv string exceeds 128 KiB (MAX_ARG_STRLEN), so a call with a longer
system prompt failed before the CLI ran: "Exec failed, error: 7 (Argument
list too long)". The backend now writes the system prompt to an
owner-only temp file, passes `--system-prompt-file <path>`, and deletes the
file when the call returns.

## Motivation

In the Linux dogfood run of `work/spec-kanban-thrown-run.spec.edn`, the
review phase failed in 94 ms with 0 tokens:

```text
Cannot run program "claude" (in directory "/root/.miniforge/worktrees/task-f28a717f"):
Exec failed, error: 7 (Argument list too long)
```

The reviewer's system prompt is `prompts/reviewer.edn` plus the `:review`
behavior addendum. For that run's two changed Clojure files the addendum
alone is 209,827 characters (211,787 bytes). The user prompt already goes
over stdin (`:prompt-via :stdin`); the system prompt was the one argument
left past the limit. macOS has no per-argument limit (1 MiB for argv and
the environment together), which is why runs there did not hit it.

The review gate then read the missing verdict as "Review not approved
(decision=nil)" and redirected the run to implement, which cannot fix a
launch failure. Every call whose system prompt passes 128 KiB fails the
same way on Linux.

## Changes in Detail

1. `components/llm/resources/llm/backends.edn`: the `:claude` backend
   declares `:system-prompt-via :file`.
2. `llm_client/system_prompt.clj` (new):
   1. `file-delivery?`: the backend declares `:system-prompt-via :file`,
      the request has a `:system`, and no `:system-prompt-file` yet.
   2. `call-with-system-prompt`: when `file-delivery?`, writes `:system`
      to a temp file from `Files/createTempFile` (owner-only, `rw-------`,
      on POSIX), calls `f` with the request plus `:system-prompt-file`,
      and deletes the file when `f` returns or throws. Otherwise calls `f`
      with the request unchanged.
3. `cli_args/claude-args`: a request with `:system-prompt-file` gets
   `--system-prompt-file <path>` and no `--system-prompt`; a request with
   only `:system` gets `--system-prompt` as before.
4. `CLIClient`'s `complete*` and `complete-stream*` run through
   `call-with-system-prompt` (via the `llm-client` facade), so a buffered
   call, a streaming call and the streaming path's buffered fallback all
   read the same file, which lives until the outer call returns.
5. A client whose exec-fn is a `capsule-exec-fn` keeps the prompt in
   argv. That exec-fn runs the CLI in a task capsule, which need not see
   this process's files (an OCI container has its own `/tmp`), so a host
   path would name nothing there. `capsule-exec-fn` now marks its fn with
   metadata, `normalize-exec-fn` keeps a wrapped fn's metadata, and the
   facade checks `completion/capsule-exec?` before file delivery.

Other backends are unchanged: none declares `:system-prompt-via`.

## Testing Plan

1. `system-prompt-test`:
   1. the `:claude` backend declares `:system-prompt-via :file`;
   2. `file-delivery?` holds only for a file backend with a system prompt
      and no file yet;
   3. `call-with-system-prompt` hands `f` a file holding the prompt and
      deletes it when `f` returns and when `f` throws; an argv backend gets
      the request unchanged;
   4. `llm/complete` and `llm/complete-stream` on a Claude client with a
      140,000-character system prompt: at exec time the command names a
      file holding the whole prompt, carries neither `--system-prompt` nor
      the prompt text, and the file is gone after the call;
   5. `capsule-exec?` holds for a `capsule-exec-fn`, also through
      `normalize-exec-fn`, and not for the host exec-fn;
   6. `llm/complete` on a Claude client built with a `capsule-exec-fn`
      sends `--system-prompt <text>` and no `--system-prompt-file`. It
      fails on `e2fe0a4`, whose command names a host `/tmp` file.
2. `args-fn-test/claude-args-system-prompt-file-test`: with
   `:system-prompt-file`, the args name the file and omit `--system-prompt`
   and the text.
3. The new tests fail on main: 7 failures and 2 errors across the backend
   declaration, both call paths and the args test.
4. All 26 llm test namespaces on the workspace dev classpath: 296 tests,
   1686 assertions. An earlier run reported a failure in
   `capture-process-cleanup-test/timeout-kills-capture-process-tree-test`
   while a dogfood run was loading the machine; that namespace passed twice
   when rerun alone. It starts and times out a fake CLI and calls nothing
   this change touches.
5. Live, with the installed `claude` CLI and a 153,051-byte system prompt
   through `llm/complete`: this branch returned the requested answer; main
   threw "Exec failed, error: 7 (Argument list too long)".
6. Under babashka (the dogfood runtime), `call-with-system-prompt` wrote,
   read and deleted the file, and `Files/createTempFile` made it
   `rw-------`. A client built with a `capsule-exec-fn` sent
   `--system-prompt`, and a host client `--system-prompt-file`.

## Deployment Plan

No migration. Each Claude CLI call with a system prompt writes one temp
file under `java.io.tmpdir` for the length of the call. A process killed
mid-call leaves that file behind, as an artifact session leaves its
settings directory.

## Related Issues/PRs

1. #798 moved the user prompt to stdin for the same error on the plan
   phase.
2. Found by the Linux dogfood loop running
   `work/spec-kanban-thrown-run.spec.edn`.

## Notes

1. The review gate's handling of a reviewer that never ran (a launch
   failure read as a rejection and redirected to implement) is left for
   its own change.
2. A capsule client's system prompt past 128 KiB still fails on a Linux
   host, as before this change: the runtime CLI gets it in argv. No
   caller builds an LLM client with `capsule-exec-fn` today; the workflow
   runner sets `:execution/exec-fn` to one in governed mode, and nothing
   reads it. Staging the prompt into the capsule through the executor's
   `copy-to!` belongs with the change that first routes a client through
   a capsule.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged
