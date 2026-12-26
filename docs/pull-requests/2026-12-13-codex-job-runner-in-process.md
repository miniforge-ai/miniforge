<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): add the in-process adapter

## Overview

A2 for #2508 implements the JobRunner port from #2846. It runs trusted workflows in the service process through
injected workflow loading and execution functions. The adapter creates no Kubernetes resources.

## Motivation

The service needs a concrete runner before PR B can connect durable admission to execution. The JobRunner brick
keeps its existing dependencies and remains opt-in.

## Changes in Detail

- Use a fixed worker pool with a cap on queued and taken launches. Admission, duplicate checks, worker take and
  shutdown share one synchronization boundary. Workflow code and callbacks execute outside that boundary.
- Invoke `claim!` before loading the workflow. A held claim receives one outcome callback. An unloadable workflow,
  thrown workflow, or invalid execution outcome records `:failed`. An unheld claim loads no workflow.
- Close admission and discard queued work together. Wait up to the configured deadline without interrupting taken
  work. Report dropped and unfinished IDs separately.
- Validate concurrency, total capacity and the shutdown wait when loading EDN.

## Testing Plan

- The JobRunner component tests pass, including malformed, incomplete and impossible settings.
- The real adapter passes all 14 shared conformance checks under the `job-service` integration project.
  The checks cover concurrency, duplicates, claim gating and shutdown.

## Deployment Plan

Base branch is `main`. This PR adds no service call site. PR B wires the runner to newly admitted jobs and durably
records claims and outcomes. The deployable composition supplies the real workflow functions. The adapter shares
the service process across runs and provides no tenant execution isolation. The environment-backed runner is
tracked in #2510.
