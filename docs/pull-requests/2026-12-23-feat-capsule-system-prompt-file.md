<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): a capsule call's system prompt goes in a file in the capsule

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2). This PR is based on #3265, which runs a governed run's agent
CLI in its task capsule. Its base branch is `feat/capsule-client-wiring` until #3265 merges.

In #3265 a capsule call keeps the system prompt in argv, since a file this process writes need not exist in the
capsule (its Known Limits 11). Linux refuses to start a program when any one argv string reaches 128 KiB, and the
reviewer's system prompt is past that. This PR writes the system prompt to a file in the capsule for a backend that
reads it from a file (Claude), and removes the file after the call.

## Motivation

Measured on 2026-12-23 in `docker.io/miniforge/task-runner:latest`
(`sha256:5fd897525cb64486c87a42a2633b721fd2f06c079ae99ef74066f30ff82c2a45`, Claude Code 2.1.332):

1. The reviewer's system prompt (`prompts/reviewer.edn` plus the `:review` behavior addendum, built with
   `phase/load-and-filter-behaviors` for two changed `llm` files) is 226,232 characters, 228,292 bytes. The
   addendum is 216,516 characters of that.
2. `claude --system-prompt "<that prompt>"` in the image exits 126, `Argument list too long`. A 131,071-byte
   argument starts; a 131,072-byte one does not.
3. A capsule call through #3265's capsule exec function (`llm/capsule-client` over a stand-in executor that runs
   each command with `podman exec` and copies a file with `podman exec -i ... cat >`, as the OCI executor copies)
   fails with `exec: Argument list too long`. With this PR
   the same call passes `--system-prompt-file /tmp/miniforge-system-<uuid>.txt`; the CLI reads the file and stops
   at `Not logged in` (the run had no credentials and no network), and the file is gone after the call. A
   missing file stops the CLI earlier, with `System prompt file not found`, so the CLI did read it.

So without this PR a governed Claude review with an addendum this size fails before its CLI starts.

## Changes in Detail

1. `system-prompt/capsule-request`: for a backend with `:system-prompt-via :file` and a request with a system
   prompt, the request gets `:system-prompt-file`, a new path under the capsule's `/tmp`
   (`/tmp/miniforge-system-<uuid>.txt`), and `:capsule-files`, `{path prompt}`. Other requests are unchanged.
2. `llm-client/call-with-system-prompt` applies it to a capsule client's request, in place of keeping the prompt
   in argv. A host client's call is unchanged (a host temp file, #2616).
3. The buffered call (`completion`) and the streaming call (`llm-client/handle-streaming`) pass the request's
   `:capsule-files` to the exec function in its opts.
4. `capsule-exec`:
   1. `copy-files!` replaces `copy-prompt!`: it copies each capsule file in before the call, then the user prompt,
      each as `copy-prompt!` copied the prompt (through a host file only this user can read, removed afterwards).
      The first failed copy returns the cataloged `:capsule/prompt-copy-failed` result, and the CLI does not run.
   2. `remove-files!` removes them after the call (`rm -f --` through `execute!`), when the call returns or throws.
      A failed removal is ignored: the files are under the capsule's `/tmp`, which goes with the capsule. An
      interrupt during the removal sets the thread's flag again, and an `Error` is rethrown.
   3. The streaming call drops `:capsule-files` from the opts it hands `stream-exec-fn`.
5. Docstrings: `llm/capsule-client`, `call-with-system-prompt`, the `capsule-exec` namespace.

## Behavior Changes

1. A governed Claude call's CLI reads its system prompt from `--system-prompt-file` in the capsule, not from
   `--system-prompt <text>`.
2. Such a call makes two more executor calls: the copy before it and the removal after it.
3. A host call, and a capsule call to a backend that takes the system prompt in argv, are unchanged.

## Known Limits

1. Codex takes the system prompt in argv (`-c developer_instructions=<json>`), and Cursor prepends it to its
   prompt, which it also takes in argv. A Codex or Cursor capsule call whose system prompt or prompt reaches
   128 KiB still fails to start, as it does on a Linux host today. Only Claude was measured.
2. When the argv is too long, the wrapper shell in the capsule never starts, so the user prompt file copied for
   that call stays in the capsule's `/tmp` until the capsule goes (seen in the #3265 measurement above). With this
   PR a Claude call's argv is short; Codex and Cursor are as in limit 1.
3. When the host thread is interrupted (a cancel or a watchdog), the `rm` may not finish, and the file stays in
   the capsule's `/tmp` until the capsule goes. It stays too when this process dies between the copy and the
   removal. A call the in-capsule supervisor stops does get its file removed: the removal runs on the host.
4. The file is in a writable `/tmp` until the CLI reads it. A process the agent left running from an earlier call
   (#3265 Known Limits 7) could rewrite it first; in argv it could not. The user prompt file has the same
   exposure.
5. The system prompt's placement is chosen by the client's capture exec function (`:exec-fn`). A client whose
   capture function runs in a capsule and whose stream function does not, which `llm/capsule-client` never makes,
   would stream on the host with a capsule path the host lacks.
6. The measurement was not a governed run: the executor was a stand-in running `podman exec`, as #3265's
   Known Limits 5 explains. The tests stub the executor's functions.
7. #3265's other limits still apply; the image contract PR comes next.

## Testing Plan

### New tests

1. `llm.capsule-exec-test/test-capsule-files-are-written-before-the-call-and-removed-after`, for a buffered and a
   streaming call, each event recorded in order (the streaming CLI's start is a stand-in for the host process):
   1. The capsule file is copied in first, then the prompt; then the CLI starts; then `rm -f -- <path>` runs.
   2. A capsule file that cannot be copied (the prompt's copy still succeeds) gives the cataloged failure, the
      CLI does not start, and the removal still runs.
   3. A CLI that throws: the file is still removed, and the error propagates.
   4. A removal that throws leaves the call's own result.
   5. A removal interrupted leaves the call's own result and the thread's interrupt flag set.
   6. A call with no capsule files removes nothing.

### Updated tests

1. `llm.system-prompt-test/capsule-client-writes-the-system-prompt-in-the-capsule-test` replaces
   `capsule-client-keeps-the-system-prompt-in-argv-test`:
   1. For `complete` and `complete-stream` on a Claude client in a capsule, with a system prompt past 128 KiB,
      the CLI gets `--system-prompt-file /tmp/miniforge-system-...` and no `--system-prompt`.
   2. The file copied in holds the whole prompt, and the call ends with `rm -f -- <path>`.
   3. A Codex client keeps the prompt in argv, copies no system file, and removes nothing.

### Counts

These ran under babashka; CI runs the bricks on the JVM.

1. `llm.capsule-exec-test` and `llm.system-prompt-test`: 20 tests, 167 assertions, 0 failures.
2. The llm brick: 32 of 35 namespaces load (3 use classes babashka lacks, untouched here), 281 tests, 1742
   assertions, 0 failures.
3. 19 mutants, each run against the two namespaces above; all killed:
   1. A capsule call's request not given the capsule file (back to argv).
   2. `:resume` kept on a capsule call.
   3. A file for every backend, or a path under the host's temp directory.
   4. The request's `:capsule-files` left out, or not passed by the buffered or the streaming call.
   5. The files not copied, copied out of order, or a failed copy ignored, in either call.
   6. The files not removed in either call; in the streaming call, removed before the CLI starts, or not when
      it throws.
   7. A removal that throws let through; an interrupt not passed on; a removal run with no files.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: the capsule client this builds on; this closes its Known Limits 11.
2. #2616: the host call's system prompt file, and the reviewer prompt size it found.
3. The governed phases PR (`feat/governed-phases-capsule-checkout`, opened with this one): the phases and gates
   read the capsule's checkout.
4. Next: the image contract (`bb`, `mktemp`, a fixed-path hook command).

## Checklist

1. [x] A failed copy is returned as the cataloged failure result; the removal never throws.
2. [x] Tests ship with the code; each new check has a mutant, and all are killed (Counts 3).
3. [x] No branch on runtime kind; the executor's own functions are passed in.
