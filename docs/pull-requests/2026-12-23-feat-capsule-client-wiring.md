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
6. A governed run runs only the phases and gates traced as reading nothing from the host worktree, and is
   refused, and ends, before any other one runs, an unknown or later one included (Known Limits 10). With the
   agent editing only the capsule's checkout, a phase that reads the host would judge, test or release content
   the agent did not write, or hand the agent host files the capsule keeps from it.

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
11. New `workflow.governed-host-reads`, an allow-list: `capsule-safe-phases` (`:plan`, `:done`) and
    `capsule-safe-gates` (`:plan-complete`, `:codex-consultation`, `:syntax`, `:lint`, `:no-secrets`, `:noop`),
    each entry with its trace in the docstring. `refusal` refuses a governed run's phase unless it is an allowed
    phase whose configured gates (the ones `apply-gate-validation` runs) are all allowed gates.
    `execution-step/execute-selected` checks it before the phase's start callback: a refused phase does not
    start or run, an `:governed-host-read-refused` error with the phase, the gates not allowed and a cataloged
    message (`:governed/host-read-phase-refused`, `:governed/host-read-gates-refused`) is recorded, and the run
    fails without redirecting to another phase. `governed?` turns the guard on at any sign of a governed run:
    mode `:governed`, a governed LLM client (`llm/client-governed?`), or the executor's `execute!`. Even an
    allowed phase is then refused (`:governed/capsule-wiring-incomplete`) unless `capsule-wired?`: mode
    `:governed`, the executor, the environment, `execute!`, and a governed client or none. The allowed phases
    and gates reach the capsule only through all of it: the artifact session checks the mode, executor and
    environment, and the gates' git and linters run in the capsule only with `execute!`. The runner builds a
    governed run's context with all of it, wrapping the client when there is one
    (`the-guard-and-the-capsule-wiring-agree-on-a-governed-run`).
12. `runner-environment/persist-workspace-at-phase-boundary!` skips the persist after a refused phase
    (`:execution/governed-refusal`, reason `:phase-refused`), and `track-unpersisted` does not note the phase.
    The phase ran nothing; before, the boundary committed the capsule's checkout as "phase completed" and
    pushed it. A commit an earlier phase's boundary held back (its gates denied it, or it could not be scanned)
    is not pushed at the refused boundary either; the run has failed.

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
7. A governed run stops at its first phase not on the allow-list, or with a gate not on it (Known Limits 10).
   canonical-sdlc stops at explore, before any agent call; quick-fix stops at implement, its first phase; a
   workflow that starts with plan runs the planner in the capsule, then stops at implement. Implement is not on
   the allow-list, so no governed run reaches the implementer. A local run is unchanged.

## Known Limits

1. No image in `runtime/images.edn` starts the policy hook or the context MCP server. The capsule session
   starts both as `bb miniforge ...` (`artifact-session`: `hook-eval`, `context-server`). Checked on 2026-12-23
   against the local images:
   1. `:default` `docker.io/library/alpine` has no `bb`.
   2. `:minimal` `docker.io/miniforge/task-runner`
      (`sha256:5fd897525cb64486c87a42a2633b721fd2f06c079ae99ef74066f30ff82c2a45`) has no `bb`.
   3. `:clojure` `docker.io/miniforge/task-runner-clojure`
      (`sha256:b0f682679b6eb018645456138c41eb8720f1917fd16a4803427bb8afa759eaef`) has `bb` but no `miniforge`
      command, so `bb miniforge` fails with `File does not exist: miniforge`. Only a checkout whose own
      `bb.edn` defines a `miniforge` task, as miniforge's does, could resolve it; that was not tried.

   The Claude hook has `"onFailure" "block"`, so a governed Claude call's tool calls are blocked, and no agent
   has the context server. The image contract PR, next, adds a fixed-path command for both. Governed mode stays
   opt-in until then.
2. HOME is new, so a git command the agent's CLI runs reads no global git config. On Kubernetes the identity the
   `git-config` init container writes (the Kubernetes capsule PR, open) is in the capsule's HOME, which
   miniforge's own git steps (`persist-workspace!`) use; a commit the agent makes itself has no identity there.
   `safe.directory` is in command scope (GIT_CONFIG_*), so it still applies.
3. The agent can still write the capsule's own HOME and `/tmp` by path. No later CLI reads them as its config,
   but miniforge's own steps in the capsule do run with that HOME, as before this PR.
4. The capsule image needs `mktemp`. The image contract PR states this.
5. Not validated on a real runtime: no governed run was made end to end for this PR, and none could pass,
   with Known Limits 1 and 12. The tests stub the executor's functions. Nothing in this PR ran a capsule call
   through the OCI or Kubernetes executor; the measurements in #3267 ran the image with `podman run` and
   `podman exec` directly.
6. In an image without `setsid`, the in-capsule supervisor tracks only the command it starts, here the wrapper
   shell, which no longer `exec`s the CLI: a stop reaches the wrapper, and the CLI runs on until the capsule is
   released. The shipped images and `alpine` have `setsid`; the image contract PR states it as required.
7. A process the agent starts in its own session (`setsid`, a daemon) outlives the call. It can find the next
   call's HOME under `/tmp` and write config there before that CLI reads it. Only the capsule's end stops it.
8. `docs/design/task-snapshot-history.md` turns governed host-worktree snapshots off in the change that routes
   the agent into the capsule. This PR leaves them on. Whether the capsule's checkout gets snapshots is that
   design's decision 3 ("Governed capsules: not now"), which this PR does not change.
9. Parallel DAG execution is not available to a governed run until each DAG task gets its own capsule.
10. The agent now edits the capsule's checkout, and nothing copies it back to the host worktree. A governed run
    allows only the phases and gates traced as reading nothing there (Behavior Changes 7), so it stops at the
    guard (`governed-host-reads`) before any other phase or gate runs. Every phase and gate the product
    registers is on the allow-list or on the reviewed-refused list of `governed-guard-registry-test`, which
    fails for a new one until someone decides. The refused ones that block the software-factory workflows:
    1. Explore loads the input's `:files-in-scope` from the host worktree (`phase/load-files-in-scope`), from
       an input `:worktree-path`, or from the process's working directory. It does not stop `..` or links, so
       input can name any host file the process can read, and the agent would get it.
    2. Implement indexes the host worktree for its context pack (`implement-context/build-context-pack`), whose
       files win over the capsule read in `resolve-existing-files`. Its session checkpoint is read and written
       there.
    3. Review rehydrates the implement artifact's files from the host worktree
       (`review-task/resolve-implement-artifact`), so the reviewer would see base content and no new files.
    4. Verify passes the host worktree path as the capsule command's workdir (`verify/run-tests-in-capsule!`),
       a path the capsule does not have.
    5. Release reads committed files' content from the host worktree (`release-state/rehydrate-committed-files`)
       for the PR metadata; the commit itself stages in the capsule.
    6. The policy-pack gates (`:policy-verify`, `:policy-review`) rehydrate a paths-only implement artifact from
       the host worktree (`policy-pack.artifact/policy-artifact`), so they would judge the base.
    7. The stale-references gate runs its git in the host worktree.
    8. The format gate reads its tool configs from the host worktree's `.miniforge/tools`, which holds the base.
       Its repair, which rewrites files there, has no caller.
    Others are refused without a full trace: pr-monitor and observe, the compliance scanner's phases (its
    execute phase applies fixes in the host worktree, commits there and opens pull requests from it), the
    deployment, security-compliance and opsv phases, and the gates `:tests-pass` (and its alias `:test`),
    `:coverage`, `:behavioral`,
    `:precommit-discipline` (git in the process's working directory), `:policy-pack`, `:review-approved`,
    `:quality-check`, `:release-ready` and the deployment and opsv gates. The guard refuses at the phase, not
    when the run is admitted, so a run that starts with plan has run it. The next PR
    (`feat/governed-phases-capsule-checkout`) makes items 3–7 read the capsule's checkout and adds each to the
    allow-list once traced. Explore and implement need their host reads moved to the capsule first; the format
    gate stays refused, and with it any implement that keeps the phase type's default gates.
11. A capsule call keeps the system prompt in argv (`call-with-system-prompt`), since a host file need not
    exist in the capsule. Linux refuses any one argv string over 128 KiB, and `backends.edn` notes the
    reviewer's system prompt runs past 200 KB (not measured for this PR), so such a call fails to start. The
    next PR copies the system prompt into the capsule as the user prompt already is.
12. A governed agent CLI gets no provider credential, so a governed Claude or Codex call stops at its CLI's
    login check (`Not logged in` for Claude, seen with the `:minimal` image and no credential). The runner's
    `acquire-execution-environment!` gives the OCI capsule only `:repo-url`, `:branch` and `:repo-path`.
    `build-launch-plan` keeps the agent's credential variables (`agent-credential-names`,
    `llm/backend-credential-env`) only from the env config's `:env`, which the runner does not set. Each call's
    HOME is new, with no login state. On main a governed run's agent call is refused before its CLI starts
    (#2847), so no governed call authenticated there either. How a credential enters the capsule is not
    settled: N11 §8.1 injects `ANTHROPIC_API_KEY` as an env var for the capsule's lifetime, N11-delta-2 (draft)
    has an egress proxy substitute opaque tokens for every credential, and the capsule's network is not
    restricted today (no `:network-profile`).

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
      runs plan; implement and release are neither started nor entered, and the run fails with
      `:governed-host-read-refused`, the phase, and the cataloged message. The same workflow run locally
      releases and completes.
   2. `a-refused-phase-ends-the-run-without-a-redirect`: a refused verify with `:on-fail :plan` ends the run;
      plan does not run again.
   3. `a-gate-off-the-list-refuses-its-phase-before-it-runs`: a plan with `:stale-references` among its gates is
      refused before it runs, the error naming that gate.
   4. `only-the-allowed-phases-and-gates-run-when-governed`: each allowed phase runs with every allowed gate;
      explore, implement, verify, review, release, compliance-execute, an unknown phase and an unnamed one are
      refused; six gates, an unknown one among them, refuse plan; none of them is refused in a local run; of
      the implement phase type's default gates, only `:format` and `:stale-references` are refused.
   5. `any-sign-of-a-governed-run-turns-the-guard-on`: the mode, a governed client or the executor's `execute!`
      alone turns it on and refuses plan as incompletely wired; the full wiring lets plan run, and the executor,
      the environment or `execute!` missing, or an unmarked client, refuses it; a local run with an unmarked
      client is not guarded.
8. `runner-preparation-test/the-guard-and-the-capsule-wiring-agree-on-a-governed-run`: a governed context has
   the mode, the governed client, `execute!`, the guard on and the full wiring, and plan runs in it; a local one
   has none of them; a governed run with no capsule gets no context.
9. `gate-denied-persist-test/a-phase-the-guard-refuses-commits-and-pushes-nothing`: no git runs after a refused
   phase; the same phase with the guard off pushes. The file's other tests turn the guard off: they are about
   the persist after a phase its gates judged, and their gates read a host repo.
   `runner-environment-persist-test`: a refused phase is not noted as unpersisted.
10. `projects/miniforge` `workflow.governed-guard-registry-test` loads every namespace under `components/*/src`
    and `bases/*/src` whose source defines a phase or gate method. Each phase and gate a src namespace
    registers (`get-phase-interceptor-method`, `get-gate`) is on the allow-list or the test's reviewed-refused
    list, the lists are disjoint, and each entry is registered; each is refused in a governed run unless
    allowed; each allowed phase's registry interceptor, with its default gates, is allowed.
11. `dag-delivered-run-test/test-the-guard-refuses-a-governed-run-before-a-phase-it-would-skip`: a governed run whose
    DAG tasks opened pull requests, at a phase each task did (`:skip-after-dag? true`, which skips in any mode), has
    the phase refused before it starts, not skipped. With a one-task landing, a governed run's verify is refused the
    same way, and at the lifecycle it is entered, not skipped (#3400's point, since a governed run's tasks do not get
    its mode). The guard skipped for a phase the lifecycle would skip fails the first test; the governed clause
    dropped from the one-task skip fails the lifecycle block.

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

6. The guard: `workflow.governed-host-reads-test`, `execution-step-test`, `dag-delivered-run-test`,
   `gate-denied-persist-test`, `runner-preparation-test` and `runner-environment-persist-test`, 38 tests, 207
   assertions, 0 failures under babashka. On the JVM, in `projects/miniforge`: `governed-guard-registry-test`,
   `governed-host-reads-test`, `gate-denied-persist-test`, `runner-preparation-test`, `execution-step-test`,
   `runner-test`, `runner-extended-test` and `runner-environment-persist-test`, 105 tests, 395 assertions, 0
   failures. 22 mutants, all killed: the guard never or always on; each of the three governed signs dropped,
   or all but the mode; the wiring unchecked, or its executor, environment, `execute!` or client check
   dropped; any phase or any gate allowed; the old deny-list of phases; `:plan`, `:syntax` or `:plan-complete`
   left off the allow-list, or `:explore` added; the refusal not failing the run, not recorded, or not marked
   for the persist; the persist or `track-unpersisted` ignoring the mark.

## Size

`bb pr-budget`: 883/600, over by the guard (Changes in Detail 11 and 12, its tests and the registry test, 383
lines).

MINIFORGE_PR_BUDGET_OVERRIDE: 883/600. The fail-closed guard lands with the capsule client, not after it.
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
