<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): pure rules for the mf update check

## Layer

Domain. One new pure namespace, `ai.miniforge.cli.update.policy`, and its tests. Nothing calls it yet.

## Depends on

- None. #3081 (release every green push to `main`) is the reason for it but not a code dependency.

## Overview

Before: `mf` has no idea whether a newer release exists, and nothing in the CLI knows how it was installed.

After: a pure namespace answers the questions an update check and `mf update` need: is this release newer, how was this
copy installed, which release asset does it run, is a check due, and may a notice print. The next PR adds the network
call, the cache, the notice and the `mf update` command on top of it.

## Motivation

With a release on every green merge (#3081), installs fall behind within hours. Agent-centric CLIs tell the user when a
newer version exists and can update themselves. Keeping the rules pure lets them be tested without a network, a clock or
a terminal.

## Changes in Detail

1. **Versions:** `parse-version` reads DateVer (`2026.12.16.1`, with or without `v`) into four longs. `newer?` compares
   them, so `2026.12.16.10` is newer than `2026.12.16.9`. A `dev` build never counts as behind.
2. **Releases:** `release-version` takes a GitHub release map and returns its version, or nil for a draft, a prerelease
   or a non-DateVer tag such as the stray `main` release.
3. **Install method:** `jar-path` decodes the jar a `jar:file:` resource URL points into. `install-method` maps it to
   `:homebrew` (a path under `Cellar/miniforge/`), `:scoop` (under `scoop/apps/miniforge/`), `:direct` (any other jar)
   or `:source` (no jar).
4. **Asset:** `asset-name` gives the direct-install asset for macOS or Linux, and nil on Windows, which installs through
   Scoop.
5. **When to check and speak:** `check-due?` allows one check a day. `notice-allowed?` needs a terminal and stays quiet
   when `CI` or `MINIFORGE_NO_UPDATE_CHECK` is set. `notice-version` combines this with `newer?`.
6. **What `mf update` does:** `upgrade-plan` returns `brew upgrade miniforge`, `scoop update miniforge`, a jar
   replacement for a direct install, or nothing for a source checkout.

## Behavior Changes

None. No existing code calls the namespace.

## Testing Plan

- `bases/cli/test/ai/miniforge/cli/update/policy_test.clj`: 10 tests, 46 assertions, covering each rule above, Windows
  path separators, an escaped jar path and the CI and opt-out switches.
- Run locally under Babashka: all pass. clj-kondo: no findings.
- The repo's pre-commit hook could not run in the authoring environment (Clojars was unreachable), so commits carry the
  documented bypass block. CI runs the full suite.

## Deployment Plan

Nothing to deploy. The next PR wires it into `mf`.

## Related Issues/PRs

- #3081: release every green push to `main`.
- Next: the update check, its cache and notice, and `mf update`.

## Checklist

- [x] Tests ship with the code
- [x] Stratum metadata and Layer headings on every def
- [x] No I/O in the namespace
- [x] Under 600 reportable lines
