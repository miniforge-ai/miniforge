<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Native Claude and Codex workers on the llm backends

## Overview

Last of three stacked PRs for the issue #2439 agent-worker contract (pilot slice D2): native
Claude and Codex workers that run inside a leased environment through the existing llm backends.
API surface class 1: in-process EDN.

## Layer

Adapters. Depends on the agent-worker lifecycle PR.

## Motivation

Issue #2439 makes native Claude and native Codex the baseline workers. They must use the existing
harness invocation, run inside the selected environment (never on the controller's machine), and
expose real capability differences.

## Changes in Detail

1. Command lines come from `llm/backends` (`:cmd`, `:args-fn` in `cli_args.clj`): prompt on stdin,
   streaming JSON, model and budget from the config. For Claude, a settings file with the tool
   allowances from `config/agent-worker/native.edn` and an MCP config naming no servers are
   written beside the turn, so the harness loads no user or project MCP servers.
   It also gets `--tools` with exactly those tools: allow rules only pre-approve, and with
   `dontAsk` a built-in tool that needs no approval, such as `Agent`, would still run. The llm
   Claude args take this as a new optional `:tools` key, which no existing caller sets.
2. A turn runs in the background inside the environment; its stream, errors and exit status land
   in files under `<workdir>/.miniforge/worker/<attempt>-<turn>/`. Every argument is single-quoted;
   the prompt never appears on a command line; credential checks print nothing. A launch that
   prints no pid failed. The workdir must be absolute; trailing separators are dropped from the turn
   directory, so `/work/` gives no empty path segment for the environment's file scope to refuse. A
   cancel that signals nothing reports false.
   A session's `artifact-paths` names its own turn's `out.jsonl` and `err.log`; the lifecycle PR
   persists those of every turn of the attempt.
3. The backend's own stream parser reads the native session id and usage. Claude reports tokens and
   cost; Codex reports tokens only, so its cost stays nil. Input counts every billed input token: Claude reports
   cache writes and reads apart from its input tokens, so they are added; Codex's cached tokens are
   already part of its input, so they are not. The stream is written inside the environment, so a
   token count that is not a non-negative integer, or a sum that would overflow a long, reads as
   unknown rather than throwing or escaping the usage schema. A Claude turn cut before its result
   frame reports the tokens its messages billed, once per message, with cost nil. Its next turn
   resumes the session the CLI announced in its `system` init frame: the llm Claude parser now
   carries that id as `:announced-session-id`, a new key the llm client and stream callbacks do not
   read, so the default product's resume and tool-call events are unchanged. A complete line the
   parser cannot read makes the usage a `stream-unparseable` anomaly naming the line, so a
   malformed result frame is not read as a partial count; the session id still comes from the
   lines that parse, and a last line with no newline yet is skipped as still being written. A
   session id that is not a non-blank string is skipped, since the next turn's session carries it.
4. Capabilities differ: Claude steers between turns (`--resume`) and observes a budget; Codex does
   neither, so a spend grant with a cost ceiling refuses it.
   `--max-budget-usd` bounds one run, so a resumed Claude turn gets the configured budget less the
   cost the attempt's earlier turns reported; it is refused when an earlier turn reported no cost
   (`spend-unknown`) or nothing is left (`budget-exhausted`). The stream is written inside the
   environment, so a cost that is negative, NaN or infinite counts as unreported, and costs are
   summed without overflow, so valid costs whose sum passes a long read as spent; an agent can still
   understate an earlier turn's cost, which gives at most the configured budget again.
5. Preflight checks the CLI, a credential and `setsid` (not POSIX) inside the environment; any one
   missing fails the selected worker. The wrapper runs under `setsid`, which does not fork for a
   background job, so it leads its own process group whose id is the wrapper pid the controller
   holds; no group id is read from a file the harness could rewrite. The harness runs in that
   group. Cancel sends TERM to the whole group, so tools the harness started stop with it; the
   wrapper only handles TERM (a handler, not an ignore, so the harness keeps the default) and then
   records the exit. Cancel first writes a `cancel` mark in the turn directory, and the wrapper
   starts the harness from a subshell that resets its handler and checks the mark before exec, so a
   TERM that reaches the wrapper before the harness exists still stops the turn (exit 143). In
   busybox, cancelling as soon as the pid appeared let the harness run on in 300 of 300 trials
   before and none after. Each cancel makes its own mark, `cancel-<its shell pid>`, a directory made
   with `mkdir`, which follows no link; anything named with the prefix counts as a mark, a dangling
   link included. A cancel whose signal fails removes only its own mark, so a request reported false
   leaves nothing to stop a later start, and a concurrent cancel that did signal keeps its mark; one
   that can neither make nor find its mark still signals but reports false. The wrapper ignores TERM
   while it records its pid, then closes its stdout, and the launch reads that stdout to its end
   before it prints the pid: no caller holds the pid, so no cancel can signal the wrapper, until it
   ignores TERM and its pid is recorded. A wrapper that ends before recording started nothing, so
   the launch releases the claim and exits 1, and a retry launches. After recording, the wrapper
   notes a TERM in a variable the subshell also checks. In busybox, a dangling link at the mark, a
   cancel during a slow rename, a TERM with no mark and a cancel sent as soon as the launch returned
   each let the harness run, or left no pid and no exit, before; each now ends the turn with 143 and
   the pid recorded. The signal is `kill -TERM -<id>`, the form busybox ash, dash and bash all read
   as a group; an empty, zero-led, 1 or non-numeric id is refused, since `-0` and `-1` reach far
   more than the turn. A turn is running while any live, non-zombie member of its group remains: the
   wrapper until it records the exit, and any tool that ignored TERM and outlived it, which must not
   be left writing to the workspace while the next turn starts. Only then does the exit file count,
   since the harness could write it early, and only as a status of 0 to 255; other text is unknown.
   The state comes from each thread's `/proc/<pid>/task/<tid>/stat`, not `kill -0`, because a PID 1
   that never reaps (such as `tail -f /dev/null`) leaves zombies that `kill -0` still answers, and a
   process whose leading thread ended shows as a zombie in its own stat while its other threads run.
   The scan reads with shell builtins, so it starts no process, and finds no member only when the
   pid namespace's last allocated pid (`/proc/loadavg`) did not change during it; otherwise a tool
   forked mid-scan, after the listed members exited, goes unseen. A stat is read whole, since a
   task's name can hold a newline; one that cannot be read whole while its task remains, a missing
   `/proc`, or five scans that never settle exit nonzero, which is returned as `status-failed` with
   its stderr, not read as an unsettled turn. A launch whose inputs fail to move started nothing, so
   it removes its claim and staged inputs and exits 1, and a retry can launch. A read the provider
   reports as `:not-found` counts as absent only once a probe in the environment finds nothing there
   and finds the nearest existing ancestor a directory it can search (a path under an unsearchable
   directory also tests as missing, and so does one under a link into it, so meeting a link whose
   target cannot be reached refuses absence), since a provider can report other read failures that
   way; any
   other answer returns the read failure. A process that leaves the group itself (its own `setsid`)
   is not tracked; releasing the environment is what stops it.
   A failed status line or stream read is returned as it is: inspect, usage and steering do not
   turn it into an unknown state, an empty stream or `native-session-unknown`. Only a stream not
   written yet (`:not-found`) reads as empty.
   A turn launches once. Each call stages the turn's inputs in a directory of its own; the launch
   line claims the turn by making `launch/`, and only the call that made it moves its inputs in and
   starts the harness, so a retry never rewrites what a running harness reads. The wrapper records
   its own pid in `launch/` before it runs the harness, and exits without running it when it cannot,
   so a launch shell that dies right after starting it leaves no harness running unrecorded. That
   call prints the pid it started, not the file. A call that loses the claim to another prints that
   pid marked `claimed`, and its caller returns it only when that launch was for its own call. A
   retry after a lost reply returns the recorded pid and starts nothing; one that finds the turn
   claimed with no pid yet removes its staged inputs and fails with `launch-in-flight`, marked
   `:call/may-still-run?`. A recorded launch or owner key that cannot be read is marked the same
   way, since that launch may be this call's.
   A new `recover` worker call reads what a start or steer that failed with `:call/may-still-run?`
   launched, under the current environment lease alone, since nothing new starts; for a later turn
   it also carries the native session id the turn before reported, which that steer resumed, so a
   recovered turn that ends before reporting its own id can still be steered. It takes the text that
   call sent and adopts the turn only when that launch was for the same call, refusing another as
   `turn-uncertain`, since another controller on the lease may hold the turn. Each launch stages an
   `owner` key, the digest of its submission's binding (run, task, lease, grant, config digest,
   attempt) and its text, which the check compares, so the same text for another submission or
   configuration is refused too. The lifecycle (this PR changes it) calls it on an identical start,
   and on a steer with the same text after an uncertain steer, which it now records; only when
   nothing launched do the launch or turn checks, spend included, run again before a new launch. A
   steer with other text is refused with `turn-uncertain`, since the turn may be running the first
   text; the turn reservation reads the uncertain steer in the same ledger update, so one recorded
   meanwhile with other text refuses it too. A turn settles only while the record still holds the
   session it started from, so a late settle cannot clear a newer turn's reservation, and a steer
   returns the session the record holds for its turn, which a concurrent recovery may have recorded
   first. A recovering steer whose session the record no longer holds after the readiness wait is
   refused as `unknown-session`. A launch can also start the harness and still come back as a plain
   failure, when the environment cannot clear the call's admission. It can also exit nonzero after
   starting the harness, as when its shell is killed, or print no pid. So every failed launch
   command returns `:call/may-still-run?`, and the start or steer is recorded as uncertain and
   recovered as above, spend grant or not; a launch that started nothing, refused before any
   provider or whose inputs could not move, is marked too, and recovery then finds nothing launched.
   Only a failure to stage the inputs, before any launch command, stays a plain failure. A launch of
   a turn that recorded its pid also adopts it only when its `owner` key matches, and otherwise
   refuses as `turn-uncertain`.
   An uncertain start or steer stays uncertain until a session replaces it, so a failed retry leaves
   it retryable, and a recorded session is never replaced by a later failure.
   The recorded pid that recovery reads is in the workspace, which the harness can write, so after a
   lost reply a harness can point it at another process group. That gives it nothing it lacks: like
   a tool that calls `setsid` itself, its processes then go untracked, and releasing the environment
   is what stops them. Keeping that record out of the harness's reach needs the environment to run
   the controller's commands under an identity the harness cannot write as.
6. `config/agent-worker/native.edn` is validated against `schema/NativeConfig` when first read:
   backend, settings-file flag, tool list, every capability and a positive command timeout. Codex
   may declare only `:budget/none` and `:steering/none`, since its llm command line takes neither a
   budget nor a session to resume. Each entry's backend and declared worker must be the ones its
   key names, so no entry launches another harness under its name. An
   invalid file makes `create` return `native-config-invalid` with the failing keys, and one that
   is not EDN returns it with the read error; a missing one still gives `worker-unavailable`.

## Testing Plan

A scripted fake environment answers the worker's shell lines: Claude and Codex command lines,
prompt, settings and MCP files, the `--tools` list (a tool left out, and an empty list), Claude cache tokens counted as
input and Codex's not added twice, Claude usage and resume from
its stream, per-message tokens from a
cut Claude turn and its resume from the init frame, a stream line that does not parse and one
still being written, a resumed turn's remaining budget and its refusals, Codex tokens without cost and no steering, a
missing CLI, credential or cancel tool, a launch with no pid, a launch that lost the claim, and a
relative workdir. Shell quoting,
status mapping, credential-name filtering, the turn directory of a workdir with a trailing slash,
and the launch and cancel lines for the harness process group are unit-tested. The group cancel was
run in the pinned busybox image: a harness that started a child process, cancelled through the
recorded group id, left neither running, and the wrapper recorded exit 143. Against a decoy group,
`kill -s TERM -<id>` sent nothing under dash (exit 2) or bash 3.2 (exit 1), while `kill -TERM -<id>`
stopped it under all three; a unit test runs the cancel line under dash, bash and, where installed,
busybox against a decoy group checked to be its own. The shipped native settings validate; a bad
timeout and a missing capability are
refused with the key named, and so are Codex settings that claim a budget or steering, and
Codex's settings stored under the Claude key. The status line checks the wrapper before the exit file. A timed-out
status line and a failed stream read reach the
caller as those failures. A start or steer whose first launch reply is lost stays uncertain across
a retry that finds the turn claimed and no pid, and is then recovered through the public API with
no spend grant and no second launch; a steer with other text is refused meanwhile. In the pinned
busybox image the generated lines ran end to end: the group id equalled the wrapper pid, a second
launch printed the same pid and left the first prompt in place, a launch line that found the turn
claimed with no pid exited 75 and removed its staged inputs, and after cancel the status stayed
`running` while a child ignoring TERM lived, then read the recorded 143. The launch lines behaved
the same under dash and bash; a unit test checks the status line where `/proc` exists. In the pinned
busybox image, an unreaped
wrapper read `running` under `kill -0` and its recorded exit under the `/proc` state. The llm parser
test checks the
init frame's id is announced and is not the
resumable `:session-id`. No real harness runs in CI.

## Deployment Plan

Nothing deploys. Real-harness rows against a cluster come with the Kubernetes provider.

## Related Issues/PRs

Issue #2439. Depends on the agent-worker lifecycle PR.

## Checklist

- [x] Native adapters with scripted-environment tests
- [ ] CI green, Copilot threads resolved, squash-merged
