<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Load phase implementations once when two tasks ask first

## Overview

The phase loader now lets one caller load the phase implementations while any other waits. Before, two threads that
asked at the same time both loaded them, and on the JVM both could fail.

## Motivation

`ensure-phase-implementations-loaded!` checked whether the phases were loaded and then required them, with no lock.
A spec run loads them once, before it splits into tasks. A plan or DAG file run (`mf run plan.edn`) has no such step:
its first tasks start in parallel, and each builds its pipeline with nothing loaded yet. On the JVM both then compile
the same namespaces at once, and one sees the other's half loaded. The run failed with errors such as
`No such var: replay/identify`, and no task started its first phase.

The integration test of PR #3050 showed it when run alone on the JVM. CI does not: it requires every test namespace of
the project before it runs any, and 65 of them require the phase code that collided. The same test passed under
Babashka, which `mf` ships on, in each of three runs.

## Changes in Detail

1. `components/phase/.../phase/loader.clj` `ensure-phase-implementations-loaded!`: checks again and loads under a
   lock.
2. The same file had five layers of functions and no stratum metadata, which the pre-commit hook rejects in a changed
   file. `load-phase-loader-configs` is folded into `configured-phase-namespaces`, its only caller, and
   `load-phase-implementations!` into `ensure-phase-implementations-loaded!`. Nothing else used either one.
3. `loader_test.clj`: a test with two first callers at once, and stratum metadata.
4. `work/tui-phase-loader-classpath.spec.edn`: names `ensure-phase-implementations-loaded!`, not the folded
   `load-phase-implementations!`.

## Testing Plan

1. `concurrent-first-calls-load-once-test` sees two loads without the lock and one with it.
2. The plan file test of PR #3050, run alone on the JVM, fails without this change and passes with it.

Not tested: a real `mf run plan.edn` with an LLM.

## Deployment Plan

Ships with the next build. No config or data migration.

## Related Issues/PRs

1. PR #3050 (plan and DAG files run in their own repository) has the test that showed this.

## Checklist

- [x] Regression test fails without the lock and passes here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `main`; depends on nothing
