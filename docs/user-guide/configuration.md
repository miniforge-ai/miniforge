<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Configuration

## LLM Backend

Miniforge uses OpenCode as the default provider/auth wrapper for LLM
access. Configure provider keys in OpenCode, then let miniforge invoke
`opencode run`.

Claude Code and Codex remain supported direct CLI backends for users who already have them configured.
Miniforge no longer accepts provider API keys directly.

### Provider Key Setup

```bash
opencode auth login
opencode models
```

### GitHub Token (for PR creation)

The release phase opens PRs with the `gh` CLI. It uses the first token it
finds in `MINIFORGE_GIT_TOKEN`, the profile's `:tokens :github` in
`$MINIFORGE_HOME/profile.edn`, `GH_TOKEN`, or
`gh auth token --hostname github.com`, so `gh auth login` is enough on a
workstation. A profile token is used
before `GH_TOKEN`, so changing `GH_TOKEN` does not change the PR's
GitHub identity while the profile has one. The capsule's git clone and
push use the same order. The release uses the token only when every URL
of every remote of the checkout, as `git remote -v` lists them, is on
github.com; a remote at a local path also leaves the token out.
On the host, release ignores `GH_TOKEN` and `GITHUB_TOKEN` unless
origin and every remote are on github.com, with a token or without one,
such as for GitHub Enterprise: it runs gh and git with both blank, so gh
uses its stored login for that host, from `gh auth login --hostname
<host>`. The release checks gh's login for that host alone. gh
reads `GH_ENTERPRISE_TOKEN` for a GitHub Enterprise Server host, and
release leaves it as it is; gh knows such a host from a saved login or
from `GH_HOST`, so a runner with only that token sets `GH_HOST`. A
release, on the host and in the sandbox, runs each `gh pr` command
against origin's repository, whatever other remotes the checkout has:
through `-R`, and on the host also `GH_REPO` and `GH_HOST`. A release
that opens a PR fails before gh runs, as `:pr-repository-unknown`, when
origin names no repository: a local path, a `file://` URL, or an SSH
address on a host other than github.com, such as a GitHub Enterprise
Server SSH origin or an SSH host alias. Give such an origin an https
URL.

## Environment Variables

| Variable | Default | Description |
|----------|---------|-------------|
| `MINIFORGE_HOME` | `~/.miniforge` | Directory for the user config file and artifacts |
| `MINIFORGE_LLM_BACKEND` | `opencode` | LLM backend; `mf config backends` lists them |
| `MINIFORGE_LLM_MODEL` | not set | Model for every role the next two leave unset |
| `MINIFORGE_AGENT_THINKING_MODEL` | not set | Model for the planner and architect |
| `MINIFORGE_AGENT_EXECUTION_MODEL` | not set | Model for every other role |
| `MINIFORGE_GIT_TOKEN`, `GH_TOKEN` | — | Token for PR creation |

With no model set, each role uses miniforge's default for the backend, or
the backend's own; [Models](../configuration.md#models) gives the order.
[Configuration Management](../configuration.md) lists the rest.

## Timeouts and Budgets

No environment variable or user-config key sets token budgets, cost
budgets, iteration limits, parallelism or LLM timeouts.
`MINIFORGE_MAX_TOKENS`, `MINIFORGE_MAX_ITERATIONS`, `MINIFORGE_MAX_PARALLEL`
and `MINIFORGE_MAX_COST_USD` appeared here before, but nothing read them.

Phase retries are set per phase in the workflow definition. Only
`:iterations` is enforced; the phase schema also accepts `:tokens` and
`:time-seconds`, but no phase reads them.

```clojure
{:phase :implement
 :gates [:syntax :lint :no-secrets]
 :budget {:iterations 5}}
```

## User Config File

Persistent configuration lives in `~/.miniforge/config.edn`. Create it
with `mf config init`, view it with `mf config list`.

```clojure
{:llm {:backend :opencode}
 ;; Optional: models per role tier. Without them each role uses its
 ;; default for the backend.
 :agents {:default-models {:thinking  "anthropic/claude-opus-4-6"
                           :execution "anthropic/claude-sonnet-4-6"}}}
```

## Priority Order

Configuration is resolved in this order (highest priority first):

1. `:spec/llm-backend` in the spec (backend only)
2. Environment variables (`MINIFORGE_*`)
3. Repository config (`.miniforge/config.edn`, `:policy-packs` only)
4. User config file (`~/.miniforge/config.edn`)
5. Built-in defaults
