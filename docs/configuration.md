<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Configuration Management

> This document covers configuration for the **Miniforge** SDLC product (CLI/TUI). MiniForge Core exposes configuration
seams that products customize via their own `app.edn`; the settings below are Miniforge-specific defaults and overrides.

## Where configuration comes from

1. Built-in defaults shipped on the classpath.
2. The user config file, `~/.miniforge/config.edn` (`$MINIFORGE_HOME/config.edn`
   when `MINIFORGE_HOME` is set).
3. A repository's `.miniforge/config.edn`, for `:policy-packs` overrides and the repository's linters and formatters
   (see [Repository linters and formatters](#repository-linters-and-formatters)).
4. The environment variables below, which override all of the above.

A spec's `:spec/llm-backend` overrides the backend for that run.

Manage the user config file with `mf config`:

```bash
mf config list              # current settings
mf config get llm.backend
mf config set <key> <value> # e.g. key llm.backend
mf config backend claude    # sets llm.backend after checking the backend is installed
mf config backends          # backends and whether each is available
mf config init | edit | reset | validate
```

## Environment variables

- `MINIFORGE_HOME` - Directory for the user config file and artifacts
  (default: `~/.miniforge`). Checkpoints and worktrees go where
  `:workflow :checkpoint-root` and `:workflow/worktree-root` in the config
  say, which default to `~/.miniforge/checkpoints` and `~/.miniforge/worktrees`.
- `MINIFORGE_LLM_BACKEND` - LLM backend for the run (default: `opencode`). Run
  `mf config backends` for the list.
- `MINIFORGE_LLM_MODEL` - Model for every role; sets `llm.model`. See [Models](#models).
- `MINIFORGE_AGENT_THINKING_MODEL` - Model for the planner and architect roles.
- `MINIFORGE_AGENT_EXECUTION_MODEL` - Model for every other role.
- `MINIFORGE_GIT_TOKEN`, `GH_TOKEN` - Token the release phase uses to open the
  PR. The order is `MINIFORGE_GIT_TOKEN`, the profile's `:tokens :github`
  (`$MINIFORGE_HOME/profile.edn`), `GH_TOKEN`, then
  `gh auth token --hostname github.com`, so a profile token wins over
  `GH_TOKEN`. The release uses the token only when
  origin's host and every URL `git remote -v` lists are on github.com.
  On the host, release ignores `GH_TOKEN` and `GITHUB_TOKEN` unless
  origin and every remote are on github.com, with a token or without
  one: it runs gh and git with both blank, so gh uses its stored login
  for that host, from `gh auth login --hostname <host>`. gh
  reads `GH_ENTERPRISE_TOKEN` for a GitHub Enterprise Server host, and
  release leaves it as it is. A release, on the host and in the sandbox, runs
  each `gh pr` command against origin's repository: through `-R`, and
  on the host also `GH_REPO` and `GH_HOST`. A release that opens a PR
  fails before gh runs, as `:pr-repository-unknown`, when origin names
  no repository: a local path, a `file://` URL, or an SSH address on a
  host other than github.com, such as a GitHub Enterprise Server SSH
  origin or an SSH host alias. Give such an origin an https URL.
- `MINIFORGE_RUNTIME` - Container runtime; see [Container runtime](#container-runtime).
- `MINIFORGE_NETWORK_MONITOR` - Set to `off` (or `false`, `0`, `no`) to turn
  off the network-drop monitor. During a streaming CLI call (`:claude`,
  `:codex`) it probes the provider every 10 s and stops the call after 3
  failed probes in a row. The probe uses the CLI's configured endpoint.
  It checks `ANTHROPIC_BASE_URL`, Bedrock and Vertex settings, or `OPENAI_BASE_URL`; otherwise it uses the provider's
  API host.
  It follows `HTTPS_PROXY`, `HTTP_PROXY`, and `NO_PROXY` as the agent CLI does.

## Models

Every role runs on the run's backend: `llm.backend`, unless the run
chooses another (the spec's `:spec/llm-backend`, for one). Choosing a
model never moves a role to another backend.

The planner and architect use the thinking tier; every other role uses
the execution tier. A role's model is the first of these that is set:

1. The tier's own setting: `[:agents :default-models :thinking]` or
   `[:agents :default-models :execution]` (`MINIFORGE_AGENT_THINKING_MODEL`,
   `MINIFORGE_AGENT_EXECUTION_MODEL`).
2. `llm.model` (`MINIFORGE_LLM_MODEL`), for both tiers.
3. Miniforge defaults to Claude Opus 4.6 for thinking and Claude Sonnet 4.6 for execution.
   This applies to `opencode` (`anthropic/...` ids), `claude`, and `anthropic-api`.
4. None: the backend's own default. The `codex` CLI uses its built-in
   default model. Miniforge runs it with `--ignore-user-config`, ignoring the model in `~/.codex/config.toml`.
   Set `llm.model` instead.
   `ollama` uses `codellama`. The `openai-api`, `gemini-api`, `openrouter`
   and `openai-compat` backends need a model, so set `llm.model` for them.

The shipped defaults set no model. An environment variable overrides the
config file key it maps to. A blank setting counts as unset, and
`mf config set llm.model nil` clears one. `claude` and `anthropic-api`
take an `anthropic/...` id without the prefix.

A setting naming a catalog model the backend does not serve is skipped.
One warning on stderr names the key, model, and backend; the next source
applies. Examples are `gpt-5.4` on `claude`, or a
Claude id on `codex` or `gemini-api`. `opencode`, `openrouter` and
`openai-compat` route to many providers and take any model.
A model the catalog does not know is used as given, since it may be newer
than the catalog.

A config file that an older `mf config init`, `set`, `backend` or `edit`
created may carry `:llm {:model "anthropic/claude-sonnet-4-5"}`. On
`opencode`, `claude` and `anthropic-api` it applies to every role; on
`codex`, `openai-api`, `gemini-api` and `ollama` it is skipped as above.
Remove it to get the defaults.

`mf config set` stores `llm.model` and the two tier keys as strings, so a
model id needs no quoting.

```bash
mf config backend codex                # roles use codex's built-in model
mf config set llm.model gpt-5.4        # every role uses "gpt-5.4"
MINIFORGE_AGENT_THINKING_MODEL=gpt-5.4-pro mf run spec.edn  # planner only
```

## What a Codex agent can do

Each role gets the same tools under Codex as under the other backends. They
come from `components/agent/resources/config/agent/tool-policy.edn`. Codex takes
no list of allowed tools, so Miniforge turns off what the role lacks:

1. The planner has no shell. It writes files and searches the web.
2. The implementer and the tester have a shell and write files.
3. The reviewer has no shell and cannot write.
4. The releaser has no shell. It writes files.

Every role reads files through Miniforge's context server. If that server cannot
start, Codex ends the call with an error. No role can make or edit images: Codex's
image tool sends the image files it edits to the model provider. No role has Codex's
apps, the tools of services connected to a ChatGPT sign-in. A call outside a role's session, such as
a judge's, can only answer.

## Codex network access

Miniforge runs `codex exec` with `--ignore-user-config` and
`approval_policy=never`, and a role with a shell runs in the
`workspace-write` sandbox. There the commands the Codex agent runs
(`git push`, `gh pr create`, package installs) have no network access.
Codex loads a project's
`.codex/config.toml` but disables it unless the project is trusted, and
`--ignore-user-config` skips `~/.codex/config.toml`, so neither file is a
supported way to turn network access on for a Miniforge run.

To give the agent's commands network access, set
`[:llm :codex :network-access?]`:

```bash
mf config set llm.codex.network-access? true
```

Each codex call then also gets
`-c sandbox_workspace_write.network_access=true`. The sandbox stays as it
is and approvals stay off. The setting is off by default.

1. It is a boolean. `mf config set` and `mf config validate` reject
   any other value, and a run with any other value in `config.edn`
   stops before its first LLM call.
2. It applies to the `codex` backend only. Other backends ignore it.
3. It applies to local runs only. A governed run
   (`--execution-mode governed`, or every run when
   `[:execution :require-governed?]` is true) is refused while it is set,
   because the agent CLI runs on the host, outside the capsule's network
   settings. Set it to `false` for a governed run.
4. Miniforge's tool policy (the command deny list in
   `components/agent/resources/config/agent/tool-policy.edn`) reaches
   Claude Code through a PreToolUse hook and OpenCode through its
   permissions. Codex gets no such list, so with this setting on, any
   command a role with a shell runs can reach any host.

A local run with the setting on prints
`Codex network access: on` under the local-mode notice.

## Timeouts and budgets

No environment variable or `config.edn` key sets LLM timeouts, token budgets or
iteration limits for a run. Earlier versions of this page listed
`MINIFORGE_LLM_TIMEOUT`, `MINIFORGE_LLM_LINE_TIMEOUT`, `MINIFORGE_LLM_MAX_TOKENS`,
`MINIFORGE_MAX_ITERATIONS`, `MINIFORGE_MAX_TOKENS`, `MINIFORGE_FAILURE_STRATEGY`,
`MINIFORGE_ARTIFACTS_DIR` and `MINIFORGE_META_*`; nothing read them, and
miniforge no longer accepts them.

The limits that do apply live in shipped resources:

1. LLM call ceilings: `components/llm/resources/llm/client-defaults.edn`
   (`:stream` and `:http`), overridden per role by the `:prompt/progress-monitor`
   block in `components/agent/resources/prompts/*.edn`.
2. Phase retries: `:budget {:iterations N}` on a phase in the workflow
   definition.
3. A governed run's time limit: 6 hours, `:governed-time-limit-seconds`
   in `components/workflow/resources/config/workflow/runner/defaults.edn`.
   The run and its capsule stop at it, and the DAG task runs it starts
   stop at it too.
   `:max-total-time-seconds` in a workflow's `:workflow/config` sets it for
   that workflow, and `mf run --max-time` for one run: seconds, or minutes
   or hours with `m` or `h`, such as `90m`. The flag wins. A local run has
   no time limit, so the flag is refused there.

## Concurrent test runs

When a spec run splits into DAG tasks, the tasks run in parallel and each
runs its own verify phase. `[:workflow :max-concurrent-test-runs]` caps how
many of them run their test command at once (default: one); the others
wait for a slot before their tests start. A Clojure test command can be a
JVM of several GB, and overlapping runs have been killed by the kernel's
out-of-memory killer, so raise the limit only on a host with the memory for
more:

```bash
mf config set workflow.max-concurrent-test-runs 2
```

A value that is not an integer from 1 to 2147483647 is logged and treated
as 1.

A verify phase's time includes its wait for a slot. Each verify in a DAG run
logs that wait as `:verify/test-slot-waited` when its tests start. The entry
holds the milliseconds in `:verify/slot-wait-ms`, with the task's `:task/id`
and `:execution/id`. A verify that a cancel or the deadline stops logs no wait.
Long waits with memory to spare are the case for raising the limit.

## Repository linters and formatters

A repository's `.miniforge/config.edn` can declare the commands that a workflow run's implement phase runs on the files
a change touches. Miniforge names no linter or formatter of its own. Both declarations are read at the task's base
commit, so an edit in the task's worktree does not change them.

```clojure
;; .miniforge/config.edn
{:lint/linters      [{:id         :clj-kondo
                      :extensions ["clj" "cljc"]
                      :command    ["bb" "lint:kondo-files"]}]
 :format/formatters [{:id         :cljfmt
                      :extensions ["clj" "cljc"]
                      :command    ["cljfmt" "fix"]}]}
```

- Each `:command` runs from the repository root, with the changed files whose extension the entry lists appended.
  `:timeout-ms` (default 5 minutes) and `:max-runs` (default 3) are optional. A linter that checks the whole
  repository sets `:scope :repository`: the changed and deleted paths only decide that it runs, and it is given those
  that pass the check below, possibly none. A formatter has no `:scope`.
- A command can rewrite the files it is given, so neither gate gives one a changed path that is not a regular file, is a
  symbolic link, passes through one, or has more than one hard link, nor one whose name is not UTF-8, holds U+FFFD, or
  would not reach the command unchanged (a non-ASCII name under a POSIX locale). A `:scope :repository` linter is given
  a deleted path only while nothing is there and no directory on its way is a link; what it reads beyond the paths it
  is given is up to its command. A warning names the changed paths that a formatter, or a linter without
  `:scope :repository`, covers but was not given; with `:lint/required? true`, those a linter covers deny the change
  instead. When this check cannot run where the checkout is, the gate denies.
- A command that cannot start where the checkout is, reaches its deadline on every run, or is ended by a signal (an
  out-of-memory kill, say) found nothing wrong with the change. When the implementer's turn succeeded and every gate
  that denied the change did so only for such commands,
  the run ends instead of returning the change to the implementer. Otherwise the implementer gets the other findings,
  without these. Declare only tools the run's environment has.
- The `:format` gate runs the formatters in the order they are declared, before the `:lint` gate. Each rewrites its
  files in place, and the phase's commit keeps what it wrote. A formatter that exits nonzero denies the phase with its
  output. One stopped for writing more output than the run keeps counts as one that reached its deadline.
- The `:lint` gate denies the phase when a linter exits nonzero, with its output, unless the task's base commit already
  fails the same way. A failing linter runs again on the base's copy of the files; when that run reports everything
  the change's run did (for a `:scope :repository` linter, prints each of its lines), the failure is a warning
  instead. `:lint/required? true` also denies a change when no linter is declared, or when a changed file's extension
  has no linter.
- A repository that declares neither key runs no linter or formatter.

## Container runtime

Per [N11-delta](../specs/normative/N11-delta-runtime-adapter.md),
miniforge runs each task inside an OCI container in governed mode
(`--execution-mode governed`). The default, local mode, runs each task
in a git worktree on the host, with the operator's privileges and no
isolation. Two layers configure
the runtime today; the third (file config) is a documented follow-up.

### Today: env var + descriptor config map

The runtime selector reads its config from a flat map with three keys
that the descriptor consumes directly:

```clojure
;; Shape consumed by ai.miniforge.dag-executor.protocols.impl.runtime.descriptor/make-descriptor
{:runtime-kind :podman
 :executable   "/opt/homebrew/bin/podman"
 :docker-path  "/usr/local/bin/docker"}  ; legacy alias for :executable when :runtime-kind is :docker
```

Keys:

- `:runtime-kind` — `:docker` or `:podman` (Phase 2 supported).
  `:nerdctl` is known but not yet supported.
- `:executable` — explicit CLI path; defaults to the kind's binary
  name resolved via `PATH`.
- `:docker-path` — legacy alias for `:executable` when `:runtime-kind`
  is `:docker`. Preserved for the pre-N11-delta config shape.

The CLI exposes one source today: the `MINIFORGE_RUNTIME` environment
variable, which sets `:runtime-kind`:

```bash
MINIFORGE_RUNTIME=podman mf runtime info
MINIFORGE_RUNTIME=docker mf doctor
```

When no kind is set, miniforge auto-probes Podman, then Docker. First
whose `info` command succeeds wins. If `MINIFORGE_RUNTIME` names a
runtime that isn't available, miniforge fails loud rather than falling
back — the whole point of explicit configuration is honoring your
choice.

### Forthcoming: `miniforge.edn` file-config block

Per N11-delta §2.1 the canonical config block lives under
`:miniforge/runtime` in the user/repo profile:

```clojure
;; .miniforge/config.edn — wire-up tracked as a follow-up
{:miniforge/runtime
 {:kind       :podman
  :executable "/opt/homebrew/bin/podman"}}
```

The selector accepts the flat map today; the loader that strips the
`:miniforge/runtime` namespace and threads it into the selector lands
in a follow-up. Until then, use `MINIFORGE_RUNTIME=...`.

### Inspecting the resolved runtime

```bash
mf runtime info       # descriptor as data (kind, exec, version, capabilities)
mf doctor             # full system check, includes runtime block
```

## Usage examples

```bash
# Use Codex CLI instead of OpenCode for one run
MINIFORGE_LLM_BACKEND=codex mf run examples/workflows/implement-feature.edn

# Keep config and artifacts for a sandbox run apart
MINIFORGE_HOME=/tmp/mf-sandbox mf run examples/workflows/implement-feature.edn
```
