<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): tell mf users once a day when a newer release is out

## Layer

Infrastructure and wiring: a cached GitHub lookup and a one-line notice that `-main` prints before running a command.

## Depends on

- #3083 (`mf update`): open. This branch is stacked on it, and the notice points at that command.
- #3082 (pure rules for the mf update check): open, under #3083.

## Overview

Before: nothing tells a user that their `mf` is behind. With a release on every green merge (#3081), that happens within
hours.

After: once a day, when `mf` runs in a terminal, it asks GitHub for the latest release and keeps the answer. When a
newer release exists it prints one line on stderr before the command runs, for example:

```text
mf 2026.12.17.1 is out (you have 2026.12.16.1). Run `mf update` to get it.
```

It says nothing in CI, when stdin or stdout is not a terminal, for `mf update` itself, or when
`MINIFORGE_NO_UPDATE_CHECK` is set.

## Motivation

The plan for continuous release pairs it with an updater, like other agent-centric CLIs. `mf update` (#3083) does the
updating; this tells people to run it, without slowing every command or adding noise to scripts and agents.

## Changes in Detail

1. **`ai.miniforge.cli.update.check`:**
   - `latest-version!` reads `<miniforge-home>/update-check.edn`. Under a day old, it uses the kept answer. Otherwise it
     asks GitHub with a 1.5 second timeout and keeps the answer with the time. When GitHub does not answer, it keeps the
     last known version and waits another day, so an offline machine pays the timeout once a day at most.
   - `notify!` checks the cheap conditions first (terminal, `CI`, the opt-out, the command), so piped and CI runs never
     touch the network. It prints the `:update/notice` message on stderr and never throws.
2. **`-main`:** calls `notify!` with the stamped version and the arguments before dispatch, so the line comes before a
   command's own output and before any command exits the process.
3. **Docs:** an "Updating" section in `docs/RELEASE.md` covers `mf update`, `--rollback`, the daily check and how to turn
   it off.

## Behavior Changes

- Interactive `mf` runs may print one line on stderr, at most once a day per new answer from GitHub.
- The first command of the day in a terminal can wait up to 1.5 seconds for GitHub.
- A new file, `update-check.edn`, appears in the miniforge home.
- Local builds report `dev`, which never counts as behind, so they get no notice.

## Testing Plan

- `bases/cli/test/ai/miniforge/cli/update/check_test.clj`: an unreadable cache, the first lookup and its cache, reuse
  within a day, a new lookup after a day, no answer from GitHub, and the notice in a terminal against each quiet case
  and a thrown error. It needs the CLI's Clojars dependencies, which this environment cannot reach, so CI runs it.
- clj-kondo: no findings. markdownlint: clean. The message catalog parses as EDN.
- Commits carry the documented hook-bypass block (Clojars unreachable). CI runs the full suite.

## Deployment Plan

Ships in the next release. Installs from before it get no notice until they update once by hand or with `mf update`.

## Related Issues/PRs

- #3081: release every green push to `main`.
- #3082: the rules the notice uses.
- #3083: `mf update`, which the notice names.

## Checklist

- [x] Tests ship with the code
- [x] Stratum metadata and Layer headings on every def
- [x] User-facing text in the message catalog
- [x] Under 600 reportable lines
