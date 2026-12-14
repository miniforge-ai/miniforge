<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

<img src="miniforge_logo.png" width="30%" alt="Miniforge" id="logo">

# Miniforge

Miniforge is an open source runtime that governs AI coding agents.

It limits what each agent can reach, checks every change before it moves on,
and holds a deploy until a signed grant allows it. The main workflow under
those controls takes a written spec to a pull request. You review the pull
request and merge it.

## What It Governs

1. **What may run.** Each agent role has a list of allowed tools in Claude Code
   and OpenCode, and anything not on the list is refused. Changes pass checks
   for syntax, lint, secrets, tests and policy rules. The test check fails when
   no test ran.
2. **Under whose authority.** A merge or a deploy that Miniforge performs needs
   a signed grant for one target and one use. A merge grant lasts 15 minutes
   and a deploy grant 30. Only a repository owner, member or collaborator can
   ask for a change in a pull request comment. Anyone else's comment never
   reaches an agent.
3. **In what isolation.** Each task works in its own git worktree. Running the
   task in a container is called governed mode, and it is not finished.
4. **With what evidence.** Each run writes its phases, gate results and
   failures to an event record on your machine. Secrets are redacted before an
   event is written. `mf events list` and `mf events show <workflow-id>` read
   the record.

The [governance page](https://miniforge.ai/governance) links each control to
the pull request that added it, and lists the work in progress.

## Known Limits

1. By default an agent runs as your user, on your machine, with your files,
   network and credentials. Its file tools are held to the task's worktree, but
   a shell command can reach outside it.
2. Do not rely on `--execution-mode governed` yet: the agent process still
   starts on the host. [#2847](https://github.com/miniforge-ai/miniforge/pull/2847)
   makes such a run refuse to start instead.
3. Codex gets no tool list from Miniforge and relies on its own sandbox. Cursor
   gets a coarser list than Claude Code and OpenCode.
4. Policy packs you add guide the agents. Only the pack that ships with
   Miniforge can stop a change.
5. Pushing a branch and opening a pull request are recorded, but need no grant.
6. The grant signing key is a file that any process running as your user can
   read.

## How It Works

Miniforge runs four nested control loops.
A team of agents does the work; a tight inner loop enforces quality at every step.
A monitor resolves reviewer feedback after delivery, and meta-agents govern the whole operation.

**Team loop** — specialized agents collaborate through phases, like a dev team
handing off work:

```text
Spec ──► Explore ──► Plan ──► Implement ──► Verify ──► Review ──► Release ──► Observe
           │            │           │            │           │          │          │
           │            │           │            │           │          │          └─ monitors PR:
           │            │           │            │           │          │             polls comments,
           │            │           │            │           │          │             fixes feedback,
           │            │           │            │           │          │             merges when ready
           │            │           │            │           │          │
           │            │           │            │           │          └─ creates branch,
           │            │           │            │           │             commits, opens PR
           │            │           │            │           │
           │            │           │            │           └─ self-reviews diff
           │            │           │            │              against spec + constraints
           │            │           │            │
           │            │           │            └─ gates: syntax, lint,
           │            │           │               no-secrets, tests-pass
           │            │           │
           │            │           └─ generates code via LLM agent
           │            │
           │            └─ decomposes spec into a task DAG
           │               with dependencies and parallel execution
           │
           └─ scans codebase, loads relevant files,
              queries knowledge base
```

**Inner loop** — inside each phase, the agent generates an artifact, validates
it against policy gates, and repairs failures automatically:

```text
generate ──► validate ──► [pass] ──► next phase
                │
                └─ [fail] ──► repair ──► re-validate
                                 │
                                 └─ [budget exhausted] ──► escalate
```

**Observe loop** — after Release creates a PR, the monitor loop runs
autonomously for up to 72 hours:

```text
poll PR ──► classify comments ──► route
               │                     │
               ├─ change request ──► fix, push, reply
               ├─ question ──────► answer, reply
               ├─ approval ──────► attempt merge
               └─ noise ─────────► skip
```

**Meta loop** — governance meta-agents supervise the entire operation at a
semantic level. Any meta-agent can halt the factory floor:

```text
┌─────────────────────────────────────────────────┐
│              Meta-Agent Coordinator              │
│                                                  │
│  Progress Monitor ─── stagnation? ──► halt       │
│  Test Quality ─────── coverage? ───► halt        │
│  Conflict Detector ── diverged? ───► halt        │
│  Resource Manager ─── over budget? ► halt        │
│  Evidence Collector ── (observe only, no halt)   │
│                                                  │
│  Any agent can halt. Decisions are observable.   │
└─────────────────────────────────────────────────┘
```

Policy gates govern every transition. Budget limits (tokens, cost, time)
enforce hard stops. All decisions produce evidence bundles for traceability.

## Quickstart

### Prerequisites

- macOS, Linux, or Windows — see [Platform Support](docs/platform-support.md)
  for the install path on each. Native Windows is in beta; WSL2 and Git Bash
  are first-class today.
- [Babashka](https://github.com/babashka/babashka#installation) (Mac/Linux:
  Homebrew or `bash <(curl …) --static`; Windows: `scoop install babashka`)
- An LLM backend: [OpenCode](https://opencode.ai/docs) CLI, [Claude Code](https://claude.ai/claude-code)
  CLI, or [Codex](https://openai.com/codex) CLI. Provider API keys for
  miniforge agent runs are configured through OpenCode.
- An OCI-compatible local container runtime (see below). [Podman](https://podman.io/)
  is the recommended default; [Docker](https://www.docker.com/) is supported.
  Other Docker-CLI hosts (Colima, OrbStack) work as `:runtime-kind :docker`.
- The [GitHub CLI](https://cli.github.com/) (`gh`), signed in with
  `gh auth login`. The release phase opens pull requests with it.

### Install and Run

The first workflow opens a pull request: miniforge pushes a branch to
`origin` and runs `gh pr create`. Fork `miniforge-ai/miniforge` and clone
your fork, so the push goes to a repository you can write to.

```bash
git clone https://github.com/<you>/miniforge.git
cd miniforge
gh repo set-default <you>/miniforge   # gh opens the PR on your fork
bb bootstrap                          # also installs mf to ~/.local/bin

# Configure provider auth for agent runs:
# opencode auth login

# Run your first workflow
mf run examples/workflows/simple-refactor.edn
```

`bb bootstrap` installs Java, Clojure CLI, clj-kondo, Polylith, and markdownlint.
It prefetches the coverage tool used by `bb ccov`, builds the CLI, and installs it as `~/.local/bin/mf`.
It reports if that directory is missing from your `PATH`.
Run `bb install:local` after pulling to update `mf`.
On macOS, bootstrap also brew-installs Podman and initializes a default `podman machine`.
It installs the repo's git hooks only when your git email is `@miniforge.ai`.
The pre-commit hook rejects other commit emails, including commits made by miniforge's release phase.
Linux users install Podman through their distro package manager, such as `apt install podman` or `dnf install podman`.
Docker users can stay on Docker by setting `MINIFORGE_RUNTIME=docker` or `:runtime-kind :docker` in config.

To check the resolved runtime: `mf doctor` (which now reports the
selected runtime + version + override hint) or `mf runtime info`
(prints the descriptor as data).

See the [Quickstart Guide](docs/quickstart.md) for a detailed walkthrough.

### Write a Spec

A spec is a description of what you want. Two fields are required:

```clojure
{:spec/title "Add input validation to the signup form"

 :spec/description
 "The signup form accepts any input without validation. Add server-side
  validation for email format, password strength (min 8 chars, 1 number),
  and username uniqueness. Return structured error messages."

 :spec/intent {:type :feature
               :scope ["src/auth/signup.clj"]}

 :spec/constraints
 ["No breaking changes to existing API"
  "All existing tests must pass"]

 :spec/acceptance-criteria
 ["Email validation rejects malformed addresses"
  "Password validation enforces minimum requirements"
  "Username uniqueness check queries the database"
  "Error messages are structured maps, not strings"]}
```

Specs can also be written as Markdown with YAML frontmatter. See
[Writing Specs](docs/user-guide/writing-specs.md).

### Run the Demo

```bash
# Watch miniforge improve itself (dogfooding demo)
bash examples/demo/run-demo.sh
```

The demo is a Bash script. On native Windows, run it from Git Bash or WSL2 —
or invoke the underlying workflow directly with `mf run
examples/demo/add-utility-function.edn`. See [Platform
Support](docs/platform-support.md) for details.

See [Demo Guide](docs/demo.md) for a guided walkthrough.

## Workflow Types

| Workflow | Phases | Use For |
|----------|--------|---------|
| **Canonical SDLC** | explore, plan, implement, verify, review, release, observe | Features, refactors, bug fixes |
| **Quick Fix** | implement, verify, done | Small, well-understood changes |

A spec runs Canonical SDLC unless it names another workflow:
`:spec/workflow-type :quick-fix` in an EDN spec, or `type: quick-fix` in
Markdown frontmatter. Canonical SDLC includes the full observe
loop — the PR monitor will autonomously address reviewer feedback after release.

## Configuration

```bash
# LLM backend: OpenCode is the default provider/auth wrapper.
opencode auth login

# Pick the backend and the default models
mf config backend opencode
export MINIFORGE_AGENT_THINKING_MODEL=anthropic/claude-opus-4-6     # planner, architect
export MINIFORGE_AGENT_EXECUTION_MODEL=anthropic/claude-sonnet-4-6  # other roles
```

There is no environment variable for token budgets or retry limits; phase
retries are set per phase in the workflow definition.

See [Configuration Guide](docs/user-guide/configuration.md) for all options.

## Architecture

Miniforge is built on a governed workflow engine with pluggable phases, agents,
and policy packs:

```text
┌─────────────────────────────────────────────────────┐
│             CLI / TUI / Web Dashboard                │
├─────────────────────────────────────────────────────┤
│  Meta Loop: Governance (can halt at any point)       │
│  Progress · Test Quality · Conflicts · Resources     │
├─────────────────────────────────────────────────────┤
│  Team Loop: Workflow Engine (phase state machine)    │
│  ┌──────┐ ┌──────┐ ┌───────┐ ┌──────┐ ┌─────────┐  │
│  │Explore│ │ Plan │ │Implmnt│ │Verify│ │ Release │  │
│  └──────┘ └──────┘ └───────┘ └──────┘ └─────────┘  │
│              ↕           ↕         ↕         ↕       │
│  ┌────────────────────────────────────────────────┐  │
│  │  Inner Loop: generate → validate → repair      │  │
│  └────────────────────────────────────────────────┘  │
│              ↕           ↕         ↕                 │
│  ┌────────┐  ┌────────┐  ┌──────────┐  ┌─────────┐  │
│  │ Agents │  │ Gates  │  │ Policies │  │Evidence │  │
│  └────────┘  └────────┘  └──────────┘  └─────────┘  │
├─────────────────────────────────────────────────────┤
│  Observe Loop: PR Monitor (poll → classify → fix)    │
├─────────────────────────────────────────────────────┤
│  DAG Executor: parallel tasks, isolated worktrees    │
├─────────────────────────────────────────────────────┤
│  LLM Backends (Claude, GPT, Gemini, Local)           │
│  Intelligent model selection · budget enforcement    │
└─────────────────────────────────────────────────────┘
```

- **Meta-agents**: Progress monitor, test quality enforcer, conflict detector,
  resource manager — governance agents that supervise execution and can halt
  the factory floor. Distributed authority, not centralized control.
- **Agents**: Planner, Implementer, Tester, Reviewer, Releaser — each
  specialized for its phase.
- **Gates**: Syntax, lint, no-secrets, tests-pass, coverage — policy enforcement
  at every transition. Failures trigger repair, not silent progression.
- **Policy packs**: Pluggable rule bundles that define what "good code" means
  for your project. The sole extension point for customization.
- **Evidence bundles**: Every phase produces a provenance chain — what was
  decided, by which agent, with what inputs, and the result.
- **DAG Executor**: Plans decompose into task graphs; tasks run in parallel
  across isolated worktrees with per-task budget limits.
- **PR Monitor**: After release, autonomously resolves reviewer feedback —
  classifies comments, pushes fixes, answers questions, attempts merge.
- **Budget enforcement**: Token, cost, and time limits are hard stops at every
  level (per-task, per-phase, per-workflow).

See [Architecture Overview](docs/user-guide/architecture.md) for details.
See [Normative Specs](specs/normative/) for the full specification.

## Project Status

**Open source and in active use.** Miniforge is actively developed and
dogfooded daily. The full pipeline (spec → PR → monitor → merge) works
end-to-end for Clojure projects, with hundreds of PRs merged using Miniforge
on itself.

See [SPEC_INDEX.md](specs/SPEC_INDEX.md) for normative specification status
and [ROADMAP.md](ROADMAP.md) for delivery priorities.

## Documentation

- [Quickstart](docs/quickstart.md) — Run your first workflow
- [Writing Specs](docs/user-guide/writing-specs.md) — How to describe work
- [Phases](docs/user-guide/phases.md) — What the pipeline does
- [Configuration](docs/user-guide/configuration.md) — Tuning and backends
- [Architecture](docs/user-guide/architecture.md) — How it works
- [Roadmap](ROADMAP.md) — Spec progress and priorities
- [Documentation Index](docs/INDEX.md) — Full navigation guide
- [Contributing](CONTRIBUTING.md) — Development setup and guidelines

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for development setup, Polylith structure,
git conventions, and the pre-commit hook.

## License

[Apache License 2.0](LICENSE)
