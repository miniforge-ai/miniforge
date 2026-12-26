<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: every workflow installs the pinned Clojure and Babashka

## Overview

The PR size check, the standards bump and the cost-table refresh now install the versions
in `.github/tool-versions.json`, as CI does.

## Motivation

The size check of #3468 failed twice on 2026-12-26, each time with `HTTP 429` from Maven
Central. It installed the newest Clojure CLI, 1.12.8.1691, which asks for Clojure 1.12.8.
CI pins 1.12.6.1673, so none of CI's dependency caches holds that Clojure. The check
restored a cache, then downloaded the rest on every run.

## Layer

Infrastructure: GitHub Actions workflows.

## Changes in Detail

1. `pr-size.yml`, `bump-standards.yml` and `refresh-cost-table.yml` read
   `.github/tool-versions.json` and pass its versions to `setup-clojure`. They had `latest`.
2. `cache_clojure_deps_test.clj` has a test that no workflow installs `latest`.

## Testing Plan

1. The new test fails when any one of the three workflows goes back to `latest`.
2. This PR's own size check runs the changed workflow.
3. The other two workflows run on a schedule, on demand, or when the standards repository
   changes. Neither ran for this PR.

## Deployment Plan

Merge to main. Nothing else to do.

## Related Issues/PRs

1. #2152 pinned the versions for CI.
2. #2928 gave each CI job a dependency cache, and the size check the caches of the others.

## Checklist

- [x] Added or updated tests.
- [x] No workflow installs `latest`.
