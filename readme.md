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
   no test ran. The one exception is a test runner that reports nothing to test
   for the change: that passes with a warning, unless the agent said the work
   was already done.
2. **Under whose authority.** A merge or a deploy that Miniforge performs needs
   a signed grant for one target and one use. A merge grant lasts 15 minutes
   and a deploy grant 30. Only a repository owner, member or collaborator can
   ask for a change in a pull request comment. Code that starts the PR monitor
   can also trust named logins; `mf pr monitor` names none. Anyone else's
   comment never reaches an agent.
3. **In what isolation.** Each task works in its own git worktree. Running the
   task in a container is called governed mode, and it is not finished.
4. **With what evidence.** Each run writes its phases, gate results and
   failures to an event record on your machine. Secrets are redacted before an
   event is written. `mf events show <workflow-id>` reads the record.

The [governance page](https://miniforge.ai/governance) links each control to
the pull request that added it, and lists the work in progress.

## Known Limits

1. By default an agent runs as your user, on your machine, with your files,
   network and credentials. In Claude Code and OpenCode its file tools are held
   to the task's worktree, but a shell command can reach outside it. Cursor's
   file tools are not held there, and Codex's sandbox holds only its writes
   there. When Git cannot create the worktree, the run stops. After an
   unexpected error it logs a warning and works in your own checkout instead.
2. `--execution-mode governed` cannot complete a run with an agent CLI yet.
   Miniforge refuses to start the CLI outside the container
   ([#2847](https://github.com/miniforge-ai/miniforge/pull/2847)), and cannot
   start it inside one yet.
3. Codex gets no tool list from Miniforge and relies on its own sandbox. Cursor
   gets a coarser list than Claude Code and OpenCode.
4. Policy packs you add to a repository guide the agents. Only the pack that
   ships with Miniforge can stop a change.
5. Pushing a branch and opening a pull request are recorded, but need no grant.
6. The grant signing key is a file that any process running as your user can
   read.

## From Spec to Pull Request

You write what you want as EDN or Markdown. Miniforge runs it through these
phases:

```text
Spec ──► Explore ──► Plan ──► Implement ──► Verify ──► Review ──► Release ──► Observe
                                  ▲            │          │
                                  └────────────┴──────────┘
                                     a failed check goes back
```

| Phase | What it does | What must pass |
|-------|--------------|----------------|
| Explore | Reads the files the spec points to | Nothing is checked |
| Plan | Splits the spec into tasks and their order | The plan has tasks, or shows the work is already done |
| Implement | An agent writes the change | Syntax, lint, secrets, and no leftover uses of a name the change removed |
| Verify | Runs the tests | Lint, tests, policy rules |
| Review | A second agent reads the diff against the spec | Reviewer approval, policy rules |
| Release | Commits, then pushes and opens the pull request | Verify and review both passed, before the push |
| Observe | Saves the pull request to a watch list | Nothing is checked |

Independent tasks run in parallel, each in its own worktree, and each opens its
own pull request. The run then merges the tasks' branches and checks the
combined change; branches that conflict fail the run. Once the tasks have opened
pull requests, the run skips its own review and release, and a failed check ends
the run instead of going back to implement.

Some checks depend on your repository. The syntax and leftover-name checks read
Clojure code only. The lint check runs the linters you declare in
`.miniforge/config.edn`. It passes when you declare none, unless you also set
`:lint/required? true`.

### When a Run Stops

1. A failed implement, verify or review check sends the change back to
   implement, with the errors.
2. The run fails after at most three tries of a phase in a row, or five returns
   to implement in total. When a plan has several tasks, each task keeps its own
   count. A task that fails stops only the tasks that depend on it, but the run
   still ends as failed.
3. Three reviews in a row with no progress also end it.
4. A failed plan or release check ends the run without a retry.
5. A linter stopped at its time limit is run again, three times in all unless
   its `:max-runs` says otherwise. If it still does not finish, or cannot
   start, the run ends and names it. The change does not go back to implement,
   because nothing was found wrong with it. After verify, the phase runs once
   more first.
6. An agent that goes silent, or runs past its role's time limit, is stopped.
   Timeouts and other provider errors get a limited number of retries before
   the run fails.
7. A rate limit ends the run at once, unless it hits a task the plan handed to
   the task graph. That task waits and runs again or moves to another allowed
   backend, or the run pauses with a checkpoint to resume later.

### After the Pull Request Opens

You review it, handle the review comments and merge it. Having Miniforge do the
last two is in progress. `mf pr monitor` polls open pull requests and sorts new
comments, but it does not act on them yet
([#2263](https://github.com/miniforge-ai/miniforge/pull/2263)), and it does not
merge ([#2750](https://github.com/miniforge-ai/miniforge/issues/2750)).

### Workflow Types

| Workflow | Phases | Use for |
|----------|--------|---------|
| **Canonical SDLC** | explore, plan, implement, verify, review, release, observe | Features, refactors, bug fixes |
| **Quick Fix** | implement, verify | Small changes; it opens no pull request |

A spec runs Canonical SDLC unless it names another workflow:
`:spec/workflow-type :quick-fix` in an EDN spec, or `type: quick-fix` in
Markdown frontmatter.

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
- For governed mode only, an OCI-compatible container runtime.
  [Podman](https://podman.io/) is the recommended default;
  [Docker](https://www.docker.com/) is supported. Other Docker-CLI hosts
  (Colima, OrbStack) work as `:runtime-kind :docker`. The default local mode
  does not use one.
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

To check the resolved runtime, run `mf doctor` (reports the selected runtime,
its version and how to override it) or `mf runtime info` (prints the
descriptor as data).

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

```text
┌──────────────────────────────────────────────────────┐
│  Surfaces: CLI, terminal UI, web dashboard           │
├──────────────────────────────────────────────────────┤
│  Software development workflows                      │
│  planner, implementer, reviewer and releaser agents  │
├──────────────────────────────────────────────────────┤
│  Governed workflow engine                            │
│  phases, gates, policy packs, grants, event record   │
├──────────────────────────────────────────────────────┤
│  Task execution: task graph, worktrees, containers   │
├──────────────────────────────────────────────────────┤
│  Model backends: agent CLIs, hosted APIs, local      │
└──────────────────────────────────────────────────────┘
```

Phases, agents and gates plug into the engine. See
[Architecture Overview](docs/user-guide/architecture.md) for details and
[Normative Specs](specs/normative/) for the full specification.

## Project Status

Miniforge is open source and in active development, and it runs on its own
repository. These are the
[merged pull requests its runs opened here](https://github.com/miniforge-ai/miniforge/pulls?q=is%3Apr+is%3Amerged+head%3Amf%2F).

When CI passes on a commit on `main`, that commit is published as a
[release](https://github.com/miniforge-ai/miniforge/releases), with builds for
macOS on Apple silicon, Linux and Windows. If the newest commit on `main` has
already passed CI, that one is published instead. Nothing is published when
the newest release already has that code or newer, or while a `release-blocker`
issue is open.
An install from a release updates with `mf update`. The quickstart builds from
source instead, and `bb install:local` updates that build.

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
