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
5. Preflight checks the CLI, its credential, `setsid`, Python 3.9+ and Linux process-group pidfd
   signaling (Linux 6.9+). A turn records the group leader's PID, start time, PID namespace and boot
   identity before the harness starts. The wrapper reports that identity directly and stays alive
   until its group's live members have drained. Status reads each thread's proc stat, including
   names with newlines, and confirms the process table did not change before declaring the group
   empty. A completed wrapper's PID may be reused, so cancellation verifies the incarnation and
   uses the kernel's group signal through a pidfd. It leaves a cancel mark before signaling and
   only removes its own mark after a failed signal. Unsupported signaling fails preflight.
   A launch whose inputs fail to move started nothing, so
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

The fake worker environment exercises CLI arguments, cached and malformed usage, lost launch
and steer replies, stream faults, status faults and capability refusals. Linux shell tests cover
launch publication, stale process identities, pidfd cancellation under available shells,
threads and surviving group members, and verified exit after drain. The Linux fixture uses tools
and decoys that it starts itself. Native harness execution against a real cluster remains a
separate qualification.

## Deployment Plan

Nothing deploys. Real-harness rows against a cluster come with the Kubernetes provider.

## Related Issues/PRs

Issue #2439. Depends on the agent-worker lifecycle PR.

## Checklist

- [x] Native adapters with scripted-environment tests
- [ ] CI green, Copilot threads resolved, squash-merged
