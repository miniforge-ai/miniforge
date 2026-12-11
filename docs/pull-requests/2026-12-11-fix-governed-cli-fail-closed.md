<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): a governed run refuses to start an agent CLI on the host

## Overview

In governed mode (`--execution-mode governed`), N11 §6.1 and §6.2 require the agent's LLM CLI (`claude`,
`codex`, `cursor-agent`) to run inside the task capsule. It has been running on the host. This PR makes a
governed run fail closed: every LLM client a governed run uses is marked governed, and a marked client
refuses any call that would start its CLI as a host process. The refusal is a failed response, as data,
with anomaly type `:unauthorized` and subtype `:anomalies.llm/host-exec-refused`. Its message comes from
the llm message catalog. Nothing is started for a refused call.

This PR does not run the CLI in the capsule. The next PR gives the governed client a capsule exec path for
both the streaming and the buffered call. Until then a governed run's agent calls are refused, and governed
runs do not complete.

A local run is unchanged: its client is not marked, and its CLI starts on the host as before.

## Motivation

Findings, checked on `origin/main` (6a7ce5f81):

1. Governed runs have been unisolated since #439 (2026-04-07). That PR (256478a8d) added
   `:execution/exec-fn`, the capsule exec function `runner-preparation/assemble-initial-context` builds,
   and nothing in any `src` tree has read it since. It was carried through 6689c9b33, dd4de2d2f (#530),
   859f3a4dd (#769), 58e1b2f47 and a16f06778 (#2049) and 9f11d3ecf (#2050); its one reader is a test added
   in a34751e46 (#2240). No `src` caller has passed `:exec-fn` or `:stream-exec-fn` to `llm/create-client`;
   only `mock-client` does. So every governed agent call ran the CLI on the host.
2. Governed Claude turns fail at startup. `artifact-session/with-session` writes the governed session's MCP
   config and Claude settings into the capsule (`/workspace/.miniforge-session/`) and hands the host CLI
   those paths. Claude 2.1.133 exits 1 before any model call when `--mcp-config` names a missing file
   ("MCP config file not found") and when `--settings` does ("Settings file not found"). It does not run
   without the PreToolUse hook.
3. Codex and Cursor run on the host, in the host worktree: Codex with `--sandbox=workspace-write` and no
   context MCP server, Cursor with `--force` and no miniforge allowlist
   (`write-cursor-permissions-for-session!` does nothing for a capsule session). Their edits are lost: the
   curator, the session readers and release read the capsule checkout, which the host CLI never wrote.
4. Kubernetes. Governed mode's Kubernetes TaskExecutor (`dag-executor`, `protocols/impl/kubernetes*`) has
   the same gap: the agent CLI runs on the host that drives the cluster, not in the task pod. In the
   agent-environment path (`agent-environment`, `agent-environment-kubernetes`), nothing runs an agent CLI
   yet: the only `AgentWorker` on main is `FakeWorker`, and the contract routes commands through
   `kubectl exec`, but the protocol does not forbid a worker that starts the CLI on the host.

## Changes in Detail

### llm: the governed mark and the refusal

1. New namespace `llm-client.governed`. `governed-client` sets `[:config :governed?]` on a client; a value
   that is not a map is returned unchanged. `host-exec-refusal` returns the refused response when the
   client is governed, its backend runs a CLI (not `http`), and any exec function the call may use is not
   a capsule exec function (`completion/capsule-exec?`). A buffered call may use the client's `:exec-fn`. A
   streaming call on a streaming backend may also use `:stream-exec-fn`, nil when the host default
   applies; a stream that ends empty is retried through `:exec-fn`.
2. `CLIClient/complete*` and `complete-stream*` check `host-exec-refusal` first. A refused call writes no
   system-prompt file, starts no process, and adds nothing to the usage ledger, so it does not mark the
   run's token count unavailable.
3. `llm/governed-client`, `llm/client-governed?` and `llm/client-with-model` on the interface.
   `client-with-model` derives a client that sends another model and keeps every other setting, the mark
   included.
4. Catalog key `:client.system/host-exec-refused`; `responses/category->type` maps
   `:anomalies.llm/host-exec-refused` to `:unauthorized`.

### Where a governed run's clients come from

Every client a governed run uses is the run's client, a client derived from it, or the CLI's selection
client. The mark is a key in the client's config, so derivation by `assoc` or `assoc-in` keeps it.

1. `mf run` (`workflow-runner/run-workflow-from-spec!`) makes two clients with `context/create-llm-client`:
   the selection client, used by `setup/select-workflow-type`, and the run client. Both now pass through
   `context/client-for-mode`, which marks them in governed mode. A refused selection call falls back to
   rule-based selection, as any failed LLM selection does.
2. The run client goes to the workflow context as `:llm-backend`. `runner-preparation/build-initial-context`
   marks `:llm-backend` again when `:execution-mode` is `:governed` (`with-governed-client`). That covers
   any caller that passes `:execution-mode :governed` to the pipeline with its own client. A DAG
   sub-workflow gets the parent's `:llm-backend`, already marked. `resume`, the plan executor and
   `webhook-serve` pass no `:execution-mode`, so their runs are local; see Known Limits.
3. Agents take the context's `:llm-backend` and derive their role's client with
   `model/resolve-llm-client-for-role`, which now uses `llm/client-with-model`: planner (and planner
   session), implementer, reviewer, tester, releaser. Submission recovery uses that role client.
4. Used as is, without derivation: the policy-pack semantic judge (`gate.policy-pack.judge`, the context's
   `:llm-client` or `:llm-backend`), the curator (`phase-software-factory.implement` passes `:llm-backend`
   as `:llm-client`), merge resolution (`dag-merge-attempt`, `dag-monitor`), the DAG task runner, the
   phase executors and `agent-factory`.
5. `CLIClient` itself derives one client per streaming call, `(assoc this :usage-ledger/record-own! ...)`,
   which keeps the mark.
6. Found and not changed: `release.clj` reads `[:execution/llm-backend]`, which nothing sets, so the
   releaser there gets nil. That is outside this PR.
7. Not reachable from a governed run: `workflow-runner/chain` (no execution mode), the TUI, `web/github`,
   `scan`, the deliberation lab, the policy-calibration runner, `doctor`.

### Backend preflight

`preflight/run-backend-preflight!` does nothing for a governed client: it neither resolves nor runs the
host CLI (`--version` and the probe). The next PR runs those checks in the capsule once it is acquired.

## Known Limits

1. An `LLMClient` that is not a map (a `reify`) cannot be marked and is not refused. None is reachable from
   a governed run.
2. An HTTP backend (`anthropic-api`, `openai-api`) starts no process and is not refused.
3. A governed client created with a capsule exec function for `:exec-fn` runs buffered calls; its streaming
   calls are refused until it also has a capsule `:stream-exec-fn`. Nothing in `src` creates one yet.
4. Resuming a governed run runs it locally, with its agents on the host. `mf resume` and
   `mf run --resume` (`main/commands/resume.clj`) pass no `:execution-mode` to the pipeline, the run's
   events do not record its mode, and the auto-resume launcher starts the same command. The resumed run
   gets a local worktree unless the user config requires governed mode. This predates this PR (a silent
   downgrade under N11 §7.3) and needs its own fix: record the mode at start and carry it on resume.
5. `mf doctor --execution-mode governed` still runs `<cli> --version` on the host. It reads the version
   only, outside a run, with no model call.

## Testing Plan

### New tests

1. `llm.governed-client-test`, with `agent-processes/start!` (every host start goes through it) replaced by
   a recorder that throws before anything runs:
   1. A governed `claude`, `codex` and `cursor` client, for `complete` and `complete-stream`: refused, with
      the subtype and type above, and nothing started.
   2. The same clients, not governed: the host CLI start is reached, with the backend's command.
   3. A governed client whose `:exec-fn` is a capsule exec function: `complete` runs in the capsule and
      starts nothing on the host; `complete-stream` is refused, since its stream exec function is the host
      one.
   4. Refused calls add nothing to the usage ledger, and a refused call with a system prompt is refused
      before the prompt is delivered (no system-prompt file).
   5. The mark: set by `governed-client`, kept by `client-with-model`; nil and a non-map are returned as is.
   6. A governed client whose stream exec function runs in the capsule but whose capture one is the host
      default: its streaming call is refused, since an empty stream retries through the capture one.
   7. A governed HTTP backend client is not refused.
2. `agent.model-test/test-a-role-client-keeps-the-governed-mark`: a client derived through
   `resolve-llm-client-for-role` from a governed client is governed, and refuses `complete` and
   `complete-stream` without calling its exec functions.
3. `workflow.runner-preparation-test`: a governed run's context carries a governed client at
   `:llm-backend` and `[:execution/opts :llm-backend]`, whose call is refused without calling its exec
   functions; a local run's context carries the client it was given, unchanged.
4. `cli.workflow-runner.governed-client-test`: `client-for-mode`; a governed `mf run` hands marked clients
   to workflow selection and to the workflow context, and a local one hands unmarked ones; the preflight
   makes no host CLI lookup, version read or probe for a governed client, and does for a local one.

### Counts

One JVM ran the four new namespaces and 15 related ones (llm interface, usage ledger, system prompt,
anomaly shape, buffered output, network access, usage-unavailable and args tests; agent model backend;
workflow runner environment; CLI preflight, context, run identity and network access): 227 tests,
1037 assertions, 0 failures, 0 errors.

### Mutants

Each was applied with `alter-var-root` in that JVM, and the four new namespaces run against it. All 9
were killed:

1. The check inverted (a client that is not governed is refused): 50 failures across the llm, agent and
   workflow tests.
2. The check removed: 38 failures.
3. A call refused only when none of its exec functions runs in the capsule:
   `test-a-capsule-exec-function-runs-a-governed-call` (the streaming case).
4. The stream exec function not checked: the same test.
5. `client-with-model` drops the mark: `test-a-role-client-keeps-the-governed-mark` and `test-the-mark`.
6. `build-initial-context` does not mark a governed run's client:
   `a-governed-run-context-carries-a-governed-client`.
7. `build-initial-context` marks a local run's client: `a-local-run-context-keeps-its-client`.
8. `client-for-mode` does not mark: `test-client-for-mode` and `test-a-spec-run-marks-its-clients-by-mode`.
9. The preflight ignores the mark: `test-the-preflight-skips-a-governed-client`.

A fresh reviewer found four more that the first tests did not catch. Tests were added, and a second
JVM ran the four new namespaces and four related ones (122 tests, 606 assertions, 0 failures) and
then the four mutants. All 4 were killed:

1. A streaming call checks only the stream exec function, not the capture one an empty stream retries
    through: `test-a-capsule-stream-path-alone-is-not-enough` (the call reaches the capsule function as
    a stream function and throws, where the real code refuses).
2. The CLI-backend condition dropped, so an HTTP backend is refused: `test-an-http-backend-is-not-refused`.
3. The check moved inside the system-prompt delivery: `test-a-refused-call-delivers-no-system-prompt`.
4. Workflow selection gets an unmarked client while the run client is marked:
    `test-a-spec-run-marks-its-clients-by-mode`, which now reads the clients where selection and the
    workflow context receive them.

## Deployment Plan

No configuration change. After this PR, a governed run's agent calls are refused until the capsule exec
path lands, so governed runs fail instead of running their agents unisolated. Local runs are unaffected.

## Related Issues/PRs

1. N11 §6.1, §6.2, §7.3 (`specs/normative/N11-task-capsule-isolation.md`).
2. #439, which added the unread `:execution/exec-fn`.
3. Next: the capsule exec path for both TaskExecutors (OCI and Kubernetes), streaming and buffered.

## Checklist

1. [x] Refusal returned as data, with its message from the catalog.
2. [x] Local mode unchanged, and tested.
3. [x] Every client derivation reachable from a governed run listed above and kept marked.
4. [x] Mutants killed (see Testing Plan): 13 of 13.
