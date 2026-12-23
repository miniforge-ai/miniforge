<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): a governed run's agent CLI runs in its task capsule

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2). The capsule exec functions (#3045), the session mounts (#3210)
and the agents' capsule sessions (#3211) are on main, but nothing connected them to a governed run. Its LLM client
was only marked governed, so every agent CLI call was refused (#2847), and its context had no session-file
functions, so every artifact session refused too.

This PR connects them:

1. A governed run's LLM client runs its buffered and its streaming calls in the run's task capsule
   (`llm/capsule-client`). The agents' role clients are derived from it and keep both.
2. The run's context carries the executor's session-file functions (`:execution/write-session-files-fn`,
   `:execution/remove-session-files-fn`), which the artifact sessions use for their read-only MCP config and hook
   settings.
3. A governed run handed a worktree executor is refused before its context is built: through that executor's
   `execute!` the agent CLI would run on this host.
4. Each CLI call in the capsule gets a new, empty HOME, so config one call's agent writes to HOME is not read by
   the next call's CLI.

## Motivation

N11 §6.1 requires the agent CLI to run in the task capsule. Until now a governed run failed closed: safe, but no
governed run could do any work.

The fresh HOME closes the gap #3210 disclosed (its Known Limits 5): the capsule's HOME is writable, and the CLIs
read user config from it. An agent could write `~/.codex/config.toml`, `~/.claude.json` or
`~/.cursor/cli-config.json` in one call and change how the next call's CLI runs.

## Changes in Detail

1. `llm/capsule-client` (`governed/capsule-client`): the client marked governed, its `:exec-fn` set to
   `capsule-exec-fn` and its `:stream-exec-fn` to `capsule-stream-exec-fn` for the given capsule map, whatever
   exec functions it had. A value that is not a map is returned unchanged, as `governed-client` returns it.
2. `runner-preparation/with-governed-client` uses it, with the capsule map `capsule` builds from the opts:
   the executor, the environment id, the capsule's own checkout (`:capsule-workdir`, then `:worktree-path`,
   then the default workdir, as before) and the executor's `execute!`, `copy-to!` and `exec-argv`.
3. `assemble-initial-context` puts `dag-exec/write-session-files!` and `dag-exec/remove-session-files!` in a
   governed run's context, and drops `:execution/exec-fn`, which nothing read.
4. `governed-capsule-missing-anomaly` also returns an `:invalid-input` anomaly (`:governed/host-executor`) when
   the executor's type is `:worktree`, which a host-guarded wrapper reports too.
5. `capsule-exec/run-in-workdir` and `run-in-workdir-reading` make HOME with
   `mktemp -d /tmp/miniforge-home.XXXXXX`, run the CLI with it, then remove it and exit with the CLI's status.
   The shell now waits for the CLI instead of `exec`-ing it, so it can remove the directory. If the workdir is
   missing, the directory and the prompt file are removed and the CLI does not run.
6. `runner-environment/refuse-network-access-when-governed!`: the docstring said the agent CLI runs on the host.
   It now says why the refusal stays: the setting lifts the Codex sandbox's own network block inside the
   capsule. The refusal itself is unchanged.

## Behavior Changes

1. A governed run's agent CLI calls run in its task capsule. They were refused.
2. A governed run's artifact sessions write their session files through the executor. They were refused for
   want of a writer.
3. A governed run handed a worktree executor fails at context build with `:invalid-input`. Before, it reached
   its agents, whose calls were refused.
4. In the capsule, each CLI call's HOME is a new directory under `/tmp`, removed when the CLI exits. A call the
   supervisor stops (its process group is killed) leaves its directory until the capsule is released.

## Known Limits

1. The shipped task images have no `bb`. The policy hook (`bb miniforge hook-eval`) and the context MCP server
   (`bb miniforge context-server`) cannot start in the capsule. The Claude hook has `"onFailure" "block"`, so
   a governed Claude call's tool calls are blocked, and no agent has the context server. The image contract
   PR, next, adds a fixed-path command for both. Governed mode stays opt-in until then.
2. HOME is new, so a git command the agent's CLI runs reads no global git config. On Kubernetes the identity the
   `git-config` init container writes (the Kubernetes capsule PR, open) is in the capsule's HOME, which
   miniforge's own git steps (`persist-workspace!`) use; a commit the agent makes itself has no identity there.
   `safe.directory` is in command scope (GIT_CONFIG_*), so it still applies.
3. The agent can still write the capsule's own HOME and `/tmp` by path. No later CLI reads them as its config,
   but miniforge's own steps in the capsule do run with that HOME, as before this PR.
4. The capsule image needs `mktemp`. The image contract PR states this.
5. No governed run was made end to end for this PR: with Known Limits 1 its Claude tool calls would be
   blocked. The tests stub the executor's functions.

## Testing Plan

### New tests

1. `llm.governed-client-test/test-a-capsule-client-runs-both-paths-in-the-capsule`: a host Claude client made a
   capsule client is governed; its buffered call runs through `execute!` and starts nothing on the host; its
   streaming call starts only the executor's exec argv on the host, with the CLI in the capsule command; a role's
   client derived with `client-with-model` keeps both functions; nil and a non-map value are returned unchanged.
2. `llm.capsule-exec-test/test-each-call-gets-a-new-empty-home`: the wrapper run by `sh`, with a stand-in
   `mktemp` first on PATH that records its arguments and makes each HOME in a test directory. Three calls, with
   and without a prompt file: each HOME is new and empty (a file one call writes is not in the next one's), the
   CLI's exit status is kept, and a missing workdir exits 1. Every HOME was asked for as
   `-d /tmp/miniforge-home.XXXXXX`, and none is left.
3. `workflow.runner-preparation-test`:
   1. `a-governed-run-context-carries-a-capsule-client`: the context's client is governed; a buffered call goes to
      `dag-exec/execute!` with the run's executor and environment, in `/workspace` (not the host worktree path),
      with `claude` in the command; a streaming call goes to `dag-exec/exec-argv` and never to `execute!`; the
      client's own exec function never runs.
   2. `a-governed-run-context-carries-the-session-file-functions`: the executor's write and remove functions and
      `execute!` are in a governed context, `:execution/exec-fn` is not; a local context has none of them.
   3. `a-governed-run-on-a-host-executor-is-refused`: a `:worktree` executor gives `:invalid-input` with
      `:executor-type :worktree`, and no call is made.

### Updated tests

1. `workflow.runner-preparation-test`: the old capsule-checkout test, which called `:execution/exec-fn`, is
   replaced by the first test above; the governed-context test, which expected every call refused, is too. The
   helper `context-for` stubs `dag-exec/executor-type`, since the test executors are keywords.

### Counts

1. The covering namespaces under babashka (`llm.capsule-exec-test`, `llm.governed-client-test`,
   `llm.agent-env-test`, `llm.system-prompt-test`, `workflow.runner-preparation-test`,
   `workflow.anomaly.build-initial-context-test`, `workflow.runner-vocabulary-test`, `workflow.host-restore-test`,
   `workflow.runner-environment-codex-network-test`): 62 tests, 782 assertions, 0 failures.
2. The llm brick under babashka: 31 of 34 namespaces load (3 use classes babashka lacks, untouched here),
   277 tests, 1670 assertions, 0 failures.
3. The workflow brick under babashka, with the phase component's test helpers on the classpath: 221 of 222
   namespaces load, 1227 tests, 5095 assertions passed, 1 failure and 8 errors. The base commit gives the same 9
   failing tests (1226 tests, 5082 passed), from classes and libraries babashka lacks. CI runs the brick on the
   JVM.
4. 13 mutants, each run against the covering namespaces, all killed:
   1. HOME not set for the CLI, in either wrapper.
   2. HOME not removed after the CLI exits.
   3. HOME not removed when the workdir is missing, in either wrapper.
   4. The CLI's exit status replaced by 0.
   5. The streaming path, or the buffered path, left on the client's own exec function.
   6. The old mark only (`governed-client`) in place of the capsule client.
   7. A worktree executor allowed.
   8. Either session-file function left out of the context.
   9. The host worktree path preferred to the capsule's checkout.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #2847: governed runs refuse a host CLI. #3045: the capsule exec functions. #3210: the OCI session mount, whose
   Known Limits 5 this closes. #3211: the agents' capsule sessions, which take the session-file functions this
   puts in the context.
2. The Kubernetes capsule PR (open): its init container's git identity is not seen by the agent's own git calls
   (Known Limits 2).
3. Next: the image contract (`bb`, `mktemp`, a fixed-path hook command).

## Checklist

1. [x] Failures returned as data (`:invalid-input` anomaly), with messages from the catalog.
2. [x] Tests ship with the code; each new check has a mutant that a test kills.
3. [x] No branch on runtime kind; the executor's own functions are passed in.
