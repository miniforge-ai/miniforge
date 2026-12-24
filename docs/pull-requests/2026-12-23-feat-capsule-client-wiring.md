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
5. A governed run's plan is not run as a DAG. A DAG task is a run on a host worktree; given this run's client,
   its agent's calls would run in this run's capsule and checkout. The whole plan goes to the run's own
   implement phase, in its capsule (`build-implement-task` passes it as `:task/plan`).
6. A governed run is refused, and ends, before any phase or gate that still reads the change's files from the
   host worktree runs (Known Limits 10). With the agent editing only the capsule's checkout, such a phase would
   judge, test or release content the agent did not write.

## Motivation

N11 §6.1 requires the agent CLI to run in the task capsule. Until now a governed run failed closed: safe, but no
governed run could do any work.

The fresh HOME closes the gap #3210 disclosed (its Known Limits 5): the capsule's HOME is writable, and the CLIs
read user config from it. An agent could write `~/.claude.json` or `~/.cursor/cli-config.json` in one call and
change how the next call's CLI runs. Codex already runs with `--ignore-user-config`, so its `~/.codex/config.toml`
was not read; other files Codex reads from HOME now start empty too.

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
   missing, the directory and the prompt file are removed and the CLI does not run. The CLI's status is taken
   in an `if`, so an exported errexit does not skip the removal. The prompt file's redirection is in a
   subshell, which `exec`s the CLI: a redirection that fails ends only the subshell, so HOME is still removed.
6. `runner-environment/refuse-network-access-when-governed!`: the docstring said the agent CLI runs on the host.
   It now says why the refusal stays: the setting lifts the Codex sandbox's own network block inside the
   capsule. The refusal itself is unchanged.
7. `execution-dag/dag-skip-reason` returns `:governed` for a governed run's plan (`:execution/mode`), after
   `:not-plan-phase` and before the other reasons, so the run does not enter `execute-plan-as-dag`. Its DAG
   tasks, merge resolution and PR conflict resolution, which all take the run's client, are not reached.
8. `llm-client/call-with-system-prompt`: a capsule client's request loses `:resume`. Each capsule call has a new
   HOME, so the transcript an earlier call's Claude CLI wrote under `~/.claude` is gone, and `--resume` with its
   id would fail the call. The implementer still records the session id; a governed retry starts a new session.
9. `N11-delta-2-egress-control.md` ("Agent placement") and `docs/design/task-snapshot-history.md` said the
   governed agent CLI runs on the host; they now say it runs in the capsule.
10. `implementer.collect`: a capsule session's files are collected from the capsule's checkout
    (`artifact-session/capsule-workdir`, the directory its session and pre-session snapshot use), not from the
    implementer's working dir. In a governed run that working dir is the host worktree, a path the capsule does
    not have, so the governed implementer's written files were not collected. `governed-session-args` uses the
    same function.
11. New `workflow.governed-host-reads`: the phases (`:verify`, `:review`, `:release`, `:compliance-execute`)
    and gates (`:policy-verify`, `:policy-review`, `:stale-references`, `:format`) that read a change's files on
    the host, or change them there.
    `refusal` gives a governed run's phase a refusal when it is one of those phases or any of its configured
    gates (the ones `apply-gate-validation` runs) is one of those gates. `execution-step/execute-selected`
    checks it before the phase's start callback: a refused phase does not start or run, an
    `:governed-host-read-refused` error with the phase, its host-reading gates and a cataloged message
    (`:governed/host-read-phase-refused`, `:governed/host-read-gates-refused`) is recorded, and the run fails
    without redirecting to another phase.

## Behavior Changes

1. A governed run's agent CLI calls run in its task capsule. They were refused.
2. A governed run's artifact sessions write their session files through the executor, on the OCI capsule. They
   were refused for want of a writer. On Kubernetes, `write-session-files!` returns `:unsupported` on main
   until the Kubernetes capsule PR (open) lands, so a Kubernetes governed run's sessions are still refused.
3. A governed run handed a worktree executor fails at context build with `:invalid-input`. Before, it reached
   its agents, whose calls were refused.
4. In the capsule, each CLI call's HOME is a new directory under `/tmp`, removed when the CLI exits. A call the
   supervisor stops (its process group is killed) leaves its directory until the capsule is released.
5. A governed run whose plan could run as a DAG gives the whole plan to its one implement phase, in its own
   capsule. Before, its DAG tasks ran on host worktrees and every agent call there was refused.
6. A governed implementer retry starts a new Claude session instead of resuming the last one.
7. A governed run stops at the first phase that is, or has a gate that is, a host reader (Known Limits 10). The
   implement phase type's default gates include `:stale-references`, and a workflow's `:gates` override cannot
   drop it (`phase.registry/policy-gates`), so a governed run stops at implement, before the implementer runs.
   It has run explore and plan by then, with the planner's call in the capsule. A local run is unchanged.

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
6. In an image without `setsid`, the in-capsule supervisor tracks only the command it starts, here the wrapper
   shell, which no longer `exec`s the CLI: a stop reaches the wrapper, and the CLI runs on until the capsule is
   released. The shipped images and `alpine` have `setsid`; the image contract PR states it as required.
7. A process the agent starts in its own session (`setsid`, a daemon) outlives the call. It can find the next
   call's HOME under `/tmp` and write config there before that CLI reads it. Only the capsule's end stops it.
8. `docs/design/task-snapshot-history.md` turns governed host-worktree snapshots off in the change that routes
   the agent into the capsule. This PR leaves them on. Whether the capsule's checkout gets snapshots is that
   design's decision 3 ("Governed capsules: not now"), which this PR does not change.
9. Parallel DAG execution is not available to a governed run until each DAG task gets its own capsule.
10. The agent now edits the capsule's checkout, and nothing copies it back to the host worktree. These phases and
    gates still read the host worktree in a governed run, so a governed run stops at the guard
    (`governed-host-reads`, Behavior Changes 7) before the first of them runs. It does not complete:
    1. Review rehydrates the implement artifact's files from the host worktree
       (`review-task/resolve-implement-artifact`), so the reviewer would see base content and no new files.
    2. Verify passes the host worktree path as the capsule command's workdir (`verify/run-tests-in-capsule!`),
       a path the capsule does not have.
    3. Release reads committed files' content from the host worktree (`release-state/rehydrate-committed-files`)
       for the PR metadata; the commit itself stages in the capsule.
    4. The policy-pack gates (`:policy-verify`, `:policy-review`) rehydrate a paths-only implement artifact from
       the host worktree (`policy-pack.artifact/policy-artifact`), so they would judge the base.
    5. The stale-references gate runs its git in the host worktree.
    6. The format gate reads and rewrites files in the host worktree.
    7. The compliance scanner's execute phase (`workflow-compliance-scanner/phases`) applies its fixes in the
       host worktree, commits there and opens pull requests from it.
    The guard refuses each of these. It does not refuse implement for its own host reads, which do not judge or
    ship the change: the implementer's context pack indexes the host worktree
    (`implement-context/build-context-pack`), and its files win over the capsule read in
    `resolve-existing-files`; the implementer's session checkpoint is read and written there. With this PR
    implement is refused anyway, for its `:stale-references` gate. The guard refuses at the phase, not when the
    run is admitted, so a refused run has already run its earlier phases. The next PR
    (`feat/governed-phases-capsule-checkout`) makes items 1–5 read the capsule's checkout and lifts the guard for
    each. Items 6 and 7 stay refused: the implement phase type's default gates include `:format`, so a governed
    run of a workflow that keeps implement's default gates (quick-fix) still stops at implement.
11. A capsule call keeps the system prompt in argv (`call-with-system-prompt`), since a host file need not
    exist in the capsule. Linux refuses any one argv string over 128 KiB, and `backends.edn` notes the
    reviewer's system prompt runs past 200 KB (not measured for this PR), so such a call fails to start. The
    next PR copies the system prompt into the capsule as the user prompt already is.

## Testing Plan

### New tests

1. `llm.governed-client-test/test-a-capsule-client-runs-both-paths-in-the-capsule`: a host Claude client made a
   capsule client is governed; its buffered call runs through `execute!` and starts nothing on the host; its
   streaming call starts only the executor's exec argv on the host, with the CLI in the capsule command; a role's
   client derived with `client-with-model` keeps both functions; nil and a non-map value are returned unchanged.
2. `llm.capsule-exec-test/test-each-call-gets-a-new-empty-home`: the wrapper run by `sh`, with a stand-in
   `mktemp` first on PATH that records its arguments and makes each HOME in a test directory. Three calls, with
   and without a prompt file: each HOME is new and empty (a file one call writes is not in the next one's), the
   CLI's exit status is kept, and a missing workdir exits 1 and removes the prompt file. The prompt file is gone
   while the CLI runs and reads it on stdin; a missing prompt file exits non-zero without running the CLI; a
   failing `mktemp` exits 1 without running it and removes the prompt file; under `bash -e` a CLI's exit 7 is
   returned by both wrappers. Every HOME was asked for as `-d /tmp/miniforge-home.XXXXXX`, and none is left.
3. `agent.implementer.collect-test/capsule-files-are-collected-from-the-capsule-checkout-test`: given the host
   worktree as the working dir, a capsule session's promoted tree is read from the capsule's checkout, after a
   call that succeeded and after one that failed.
4. `workflow.dag-activation-diagnostics-test/skip-reason-governed`: a governed plan is not run as a DAG
   (`:governed`); a local one is not skipped for that reason.
5. `llm.system-prompt-test`: a capsule client's call drops `--resume`; a host client's keeps it.
6. `workflow.runner-preparation-test`:
   1. `a-governed-run-context-carries-a-capsule-client`: the context's client is governed; a buffered call goes
      to `dag-exec/execute!` with the run's executor and environment, in `/capsule/checkout` (not the host
      worktree path), with `claude` in the command; a streaming call goes to `dag-exec/exec-argv` and never to
      `execute!`.
   2. `a-governed-run-context-carries-the-session-file-functions`: the executor's write and remove functions and
      `execute!` are in a governed context, `:execution/exec-fn` is not; a local context has none of them.
   3. `a-governed-run-on-a-host-executor-is-refused`: a `:worktree` executor gives `:invalid-input` with
      `:executor-type :worktree`.
7. `workflow.governed-host-reads-test`, stepping a pipeline through `execution/execute-phase-step`:
   1. `a-governed-run-with-no-verify-stops-before-release`: a workflow of plan, implement and release, governed,
      runs plan and implement; release is neither started nor entered, and the run fails with
      `:governed-host-read-refused`, the phase, and the cataloged message. The same workflow run locally
      releases and completes.
   2. `a-refused-phase-ends-the-run-without-a-redirect`: a refused verify with `:on-fail :implement` ends the run;
      implement does not run again.
   3. `a-host-reading-gate-refuses-its-phase-before-it-runs`: an implement with `:stale-references` among its
      gates is refused before it runs, the error naming that gate.
   4. `each-host-reader-is-refused-only-when-governed`: each of the four phases and four gates is refused in a
      governed run and not in a local one; implement with `:syntax`, `:lint` and `:no-secrets`, and plan, are
      not refused.

### Updated tests

1. `workflow.runner-preparation-test`: the old capsule-checkout test, which called `:execution/exec-fn`, is
   replaced by the first test above; the governed-context test, which expected every call refused, is too. The
   helper `context-for` stubs `dag-exec/executor-type`, since the test executors are keywords. The capsule
   checkout differs from the host worktree path (`/capsule/checkout`), so a call in the wrong one fails. The
   restored-run test makes a call and checks it reaches the capsule.
2. `agent.implementer.collect-test/session-checkpoint-is-not-collected-test`: the capsule case's context
   carries `:execution/capsule-workdir`, as a governed context does.

### Counts

These ran under babashka on this branch after merging main `ca09d5713`; CI runs the bricks on the JVM.

1. The covering namespaces (`llm.capsule-exec-test`, `llm.governed-client-test`, `llm.agent-env-test`,
   `llm.system-prompt-test`, `workflow.runner-preparation-test`, `workflow.anomaly.build-initial-context-test`,
   `workflow.runner-vocabulary-test`, `workflow.host-restore-test`,
   `workflow.runner-environment-codex-network-test`, `workflow.dag-activation-diagnostics-test`): 78 tests,
   829 assertions, 0 failures.
2. The llm brick: 32 of 35 namespaces load (3 use classes babashka lacks, untouched here), 280 tests, 1708
   assertions, 0 failures.
3. The agent brick: 78 of 78 namespaces, 751 tests, 3843 assertions passed, 0 failures, 1 error:
   `invoke-catch-rethrows-errors` constructs a `StackOverflowError` by reflection, which babashka's native
   image does not register. This PR does not change that test or the code it covers.
4. The workflow brick, with the phase component's test helpers on the classpath: 222 of 223 namespaces load,
   1231 tests, 5123 assertions passed, 1 failure and 8 errors. They are the same 9 failing tests main gives
   (checked at `f41836d42`), from classes and libraries babashka lacks.
5. 28 mutants, each run against the covering namespaces; all but one killed:
   1. HOME not set for the CLI, in either wrapper.
   2. HOME not removed after the CLI exits, in either wrapper.
   3. HOME not removed when the workdir is missing, in either wrapper.
   4. The CLI's exit status replaced by 0, in either wrapper.
   5. The streaming path, or the buffered path, left on the client's own exec function.
   6. The old mark only (`governed-client`) in place of the capsule client.
   7. A worktree executor allowed.
   8. Either session-file function left out of the context.
   9. The host worktree path preferred to the capsule's checkout.
   10. A governed plan run as a DAG (the `:governed` skip removed).
   11. `:resume` kept on a capsule call.
   12. The CLI's status taken without `if`, in either wrapper (errexit skips the removal).
   13. The implementer's promoted or written files read from its working dir, not the capsule's checkout.
   14. The prompt file kept while the CLI runs.
   15. The CLI run without the prompt file as its stdin.
   16. The prompt file kept when the workdir is missing, or when `mktemp` fails.
   17. A failing `mktemp` ignored, in either wrapper (the CLI would run with an empty HOME).
   18. The prompt file's redirection on the group, not in a subshell: survives. Every shell tried (macOS
       `sh` and `bash --posix`, `dash`, busybox `sh` in `task-runner`, `alpine`'s `sh`, each also with `-e`)
       carries on after the failed redirection in an `if` condition, so HOME is removed either way. The
       subshell stays because POSIX (2.8.1) lets a non-interactive shell exit on a redirection error of a
       compound command, which would skip the removal.

6. The guard: `workflow.governed-host-reads-test`, `workflow.execution-step-test` and
   `workflow.dag-delivered-run-test`, 14 tests, 117 assertions, 0 failures; 13 mutants, all killed: the mode
   check never or always true; `:verify`, `:review`, `:release`, `:compliance-execute`, `:format` or
   `:policy-verify` left out of its sets; the gates ignored; the refusal not failing the run, or not recorded;
   the check after the start callback; the refused phase redirected instead of failing the run.

## Size

`bb pr-budget`: 647/600, over by the guard (Changes in Detail 11 and its tests, 147 lines).

MINIFORGE_PR_BUDGET_OVERRIDE: 647/600. The fail-closed guard lands with the capsule client, not after it.
Releases are cut on every green main push. Without the guard, a governed run of a workflow with no verify phase
would release capsule code that its policy gates and reviewer judged on the host's base content.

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
2. [x] Tests ship with the code; each new check has a mutant, and all but one are killed (Counts 5).
3. [x] No branch on runtime kind; the executor's own functions are passed in.
