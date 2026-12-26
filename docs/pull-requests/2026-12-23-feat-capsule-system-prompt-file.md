<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): a capsule call's system prompt is a read-only session file

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2). This PR is based on #3265, which runs a governed run's agent
CLI in its task capsule. Its base branch is `feat/capsule-client-wiring` until #3265 merges.

In #3265 a capsule call keeps the system prompt in argv, since a file this process writes need not exist in the
capsule (its Known Limits 11). Linux refuses to start a program when any one argv string reaches 128 KiB, and the
reviewer's system prompt is past that. This PR hands a backend that reads its system prompt from a file (Claude)
the prompt as a session file: the executor's `write-session-files!` writes it before the call into the
directory the capsule mounts read-only at `/run/miniforge-session`, and `remove-session-files!` removes it
after. A call that needs a session file and cannot get one is refused before its CLI starts.

## Motivation

Measured on 2026-12-23 in `docker.io/miniforge/task-runner:latest`
(`sha256:5fd897525cb64486c87a42a2633b721fd2f06c079ae99ef74066f30ff82c2a45`, Claude Code 2.1.332):

1. The reviewer's system prompt (`prompts/reviewer.edn` plus the `:review` behavior addendum, built with
   `phase/load-and-filter-behaviors` for two changed `llm` files) is 226,232 characters, 228,292 bytes. The
   addendum is 216,516 characters of that.
2. `claude --system-prompt "<that prompt>"` in the image exits 126, `Argument list too long`. A 131,071-byte
   argument starts; a 131,072-byte one does not.
3. A capsule call through #3265's capsule exec function (`llm/capsule-client` over a stand-in executor that runs
   each command with `podman exec`) fails with `exec: Argument list too long`.
4. A host directory mounted read-only at `/run/miniforge-session` (`podman run -v <dir>:/run/miniforge-session:ro`,
   as `session-files/with-session-mount` mounts it), empty when the container started. A 228,292-byte
   `<id>/system-prompt.txt` written there on the host 8 seconds later appeared in the container whole, and
   `claude -p hi --system-prompt-file /run/miniforge-session/<id>/system-prompt.txt` stopped at `Not logged in`
   (no credentials, no network). A missing file stops it earlier, with `System prompt file not found`, so the CLI
   did read the file. Root in the container cannot write or remove it: `Read-only file system`. Podman 5 on
   macOS, its VM sharing the host directory.

So without this PR a governed Claude review with an addendum this size fails before its CLI starts.

## Changes in Detail

1. `system-prompt/capsule-request`: for a backend with `:system-prompt-via :file` and a request with a system
   prompt, the request gets `:capsule-session`, `{:id "system-<uuid>" :files {"system-prompt.txt" prompt}}`, and,
   when the client has a session directory, `:system-prompt-file <session-dir>/system-prompt.txt`. Other requests
   are unchanged.
2. `llm-client/call-with-system-prompt` applies it to a capsule client's request, with the session directory its
   exec function carries (`completion/capsule-session-dir`), in place of keeping the prompt in argv. A host
   client's call is unchanged (a host temp file, #2616).
3. The buffered call (`completion`) and the streaming call (`llm-client/handle-streaming`) pass the request's
   `:capsule-session` to the exec function in its opts.
4. `capsule-exec`, for a call with a session:
   1. `session-refusal`: a capsule without `:write-session-files!`, `:remove-session-files!` or `:session-dir`
      gives the cataloged `:capsule/session-files-unavailable` result; nothing is written or run, and the
      streaming call asks the executor for no exec argv.
   2. `write-session!` writes the session before the prompt copy and the CLI. A failed write gives
      `:capsule/session-files-failed`; a write whose directory is not `(session-dir id)`, where the CLI reads
      the file, gives `:capsule/session-files-misplaced`. The CLI does not start.
   3. `remove-session!` removes it when the call returns or throws. A failed removal is ignored: the capsule's
      release deletes its session directory (`oci-cli` `release-environment!`). An interrupt during the removal sets
      the thread's flag again, and an `Error` is rethrown.
   4. The streaming call asks the executor for its exec argv only after both refusals (the env entries, the
      session), as the buffered call runs nothing before them.
   5. Both exec functions carry the capsule's `:session-dir` in their metadata.
   6. A call without a session runs as in #3265, also on a capsule without the session functions.
5. `dag-executor/capsule-session-dir`: the capsule path of a session's directory (`capsule-paths/session-dir`),
   for the runner.
6. `runner-preparation`: the capsule map it builds for `llm/capsule-client` gets the executor's
   `write-session-files!` and `remove-session-files!` and `capsule-session-dir`.
7. Usage ledger: a capsule call refused or failed before its CLI starts is not counted.
   1. `capsule-exec/not-started` builds those results, marked `:not-started?`: the env refusal, the session
      refusal and the session write failures, a failed prompt copy, and a stream with no exec argv. `failure`
      stays for an executor error or a result with no exit code, where the CLI may have run.
   2. The buffered call (`completion`) and the streaming call's error response (`handle-streaming`) carry the
      mark.
   3. `usage-ledger/record` leaves the totals unchanged for a marked response. Before, each such call added a
      call and marked tokens and cost unknown, the Kubernetes `:unsupported` session write included.
8. Catalog: `:capsule/session-files-unavailable`, `:capsule/session-files-failed` and
   `:capsule/session-files-misplaced` in `llm` en-US.
9. Docstrings: `llm/capsule-client`, `call-with-system-prompt`, the `capsule-exec` namespace.

## Behavior Changes

1. A governed Claude call's CLI reads its system prompt from `--system-prompt-file` under
   `/run/miniforge-session`, mounted read-only, not from `--system-prompt <text>`.
2. Such a call writes the session directory on the host before it and deletes it after. Neither runs a process
   in the capsule.
3. On Kubernetes, `write-session-files!` returns `:unsupported` (`:kubernetes/no-session-mount`) until #3254 adds
   the pod's session mount. So a governed Kubernetes Claude call with a system prompt is refused with
   `:capsule/session-files-failed`, where #3265 kept the prompt in argv.
4. A run's usage totals leave out a capsule call that never started its CLI. A capsule call whose executor
   failed is still counted, with its usage unknown.
5. A host call, and a capsule call to a backend that takes the system prompt in argv, are unchanged.

## Known Limits

1. Codex takes the system prompt in argv (`-c developer_instructions=<json>`), and Cursor prepends it to its
   prompt, which it also takes in argv. A Codex or Cursor capsule call whose system prompt or prompt reaches
   128 KiB still fails to start, as it does on a Linux host today. Only Claude was measured.
2. The user prompt is still copied to the capsule's writable `/tmp` (`copy-prompt!`, #3265). A process the agent
   left running from an earlier call (#3265 Known Limits 7) could rewrite it before the CLI reads it. When the
   argv is too long, the wrapper shell never starts, so that file stays in `/tmp` until the capsule goes.
3. When this process dies between the write and the removal, the session directory stays on the host under the
   executor's session root, as the capsule's own session directory does.
4. The system prompt's placement is chosen by the client's capture exec function (`:exec-fn`). A client whose
   capture function runs in a capsule and whose stream function does not, which `llm/capsule-client` never makes,
   would stream on the host with a capsule path the host lacks.
5. The measurements were not a governed run: items 3 and 4 ran the image with `podman run` and `podman exec`
   directly, as #3265's Known Limits 5 explains. The tests stub the executor's functions.
6. #3265's other limits still apply; the image contract PR comes next.

## Testing Plan

### New tests

1. `llm.capsule-exec-test/test-the-capsule-session-is-written-before-the-call-and-removed-after`, for a buffered
   and a streaming call, each event recorded in order (the streaming CLI's start is a stand-in for the host
   process):
   1. The session is written, then the prompt copied; then the CLI starts; then the session is removed.
   2. A failed write, or one to another directory, gives its cataloged failure; the CLI does not start, and the
      removal still runs.
   3. A CLI that throws: the session is still removed, and the error propagates.
   4. A removal that throws leaves the call's own result.
   5. A capsule without each of the three session keys refuses the call; nothing is written, copied or run, and
      no exec argv is asked for.
2. In the same test: a removal that throws an `Error` propagates it; an interrupted removal leaves the call's own
   result and the thread's interrupt flag set; a call without a session writes and removes nothing, also on a
   capsule without the session functions; both exec functions carry the session directory.
3. `llm.usage-ledger-test/a-capsule-call-that-never-started-is-not-counted-test`: for `complete` and
   `complete-stream` on a capsule client with a ledger, a failed prompt copy, no session directory and an
   unsupported session write leave the totals empty, and so does a stream with no exec argv. A buffered call
   whose executor failed is counted, its usage unknown. `record-folds-calls-tokens-and-cost-test`: a
   `:not-started?` response leaves the totals as they were.
4. `llm.capsule-exec-test`: each never-started failure is marked `:not-started?`; an executor error and a result
   with no exit code are not.
5. `workflow.runner-preparation-test`: the governed capsule client writes a call's system prompt as a session
   file through the executor and removes it.

### Updated tests

1. `llm.system-prompt-test/capsule-client-writes-the-system-prompt-in-the-capsule-test` replaces
   `capsule-client-keeps-the-system-prompt-in-argv-test`:
   1. For `complete` and `complete-stream` on a Claude client in a capsule, with a system prompt past 128 KiB,
      the session holds the whole prompt, the CLI gets `--system-prompt-file` under the capsule's session
      directory (a made-up root in the test) and no `--system-prompt`, nothing is copied to a writable path, and
      the session is removed.
   2. Two calls on one capsule get two sessions, each removing its own.
   3. A capsule stream that comes back empty: its buffered fallback writes the session again, and both CLIs get
      the same file path.
   4. A capsule client without a session directory is refused before its CLI runs.
   5. A Codex client keeps the prompt in argv and writes no session.

### Counts

These ran under babashka unless noted; CI runs the bricks on the JVM.

1. `llm.capsule-exec-test`, `system-prompt-test`, `usage-ledger-test`, `usage-unavailable-test` and
   `workflow.runner-preparation-test`: 54 tests, 370 assertions, 0 failures.
2. The llm brick: 32 of 35 namespaces load (3 use classes babashka lacks, untouched here), 282 tests, 1797
   assertions, 0 failures.
3. On the JVM, in `projects/miniforge`: `llm.usage-ledger-test`, `usage-unavailable-test`, `capsule-exec-test`,
   `system-prompt-test`, `governed-client-test`,
   the three namespaces babashka cannot load (`interface-test`, `agent-process-exit-test`, `network-health-test`),
   and `workflow.runner-preparation-test`, `governed-guard-registry-test` and `governed-host-reads-test`: 158
   tests, 1111 assertions, 0 failures.
4. 35 mutants, each run against the namespaces in item 1; all killed:
   1. The refusal off, or not checking the remover or the session directory; the streaming call asking for its
      exec argv before the refusal.
   2. The session not written in either call; a failed or misplaced write let through.
   3. The session not removed in either call; an interrupt not passed on; an `Error` from the removal swallowed.
   4. The session directory left out of the exec functions' metadata, or of the client's call.
   5. No file path on the request, a path under `/tmp`, the mount's path hard-coded in place of the capsule's
      session directory, or one session id for every call.
   6. The buffered or the streaming call not passing the request's session.
   7. The runner's capsule map without the session writer or the session directory.
   8. The ledger counting a never-started call; the buffered or the streaming call dropping the mark; the mark
      left off `not-started`, or off each of its seven callers; an executor error or a result with no exit code
      marked as never started.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: the capsule client this builds on; this closes its Known Limits 11.
2. #3254: the Kubernetes capsule's session mount (Behavior Changes 3).
3. #2616: the host call's system prompt file, and the reviewer prompt size it found.
4. The governed phases PR (`feat/governed-phases-capsule-checkout`): the phases and gates read the capsule's
   checkout.
5. Next: the image contract (`bb`, `mktemp`, a fixed-path hook command).

## Checklist

1. [x] A call that needs a session file and cannot get one is refused with a cataloged result before its CLI
   starts; a failed removal is ignored, and an `Error` from it is rethrown.
2. [x] Tests ship with the code; each new check has a mutant, and all are killed (Counts 4).
3. [x] No branch on runtime kind; the executor's own functions are passed in.
