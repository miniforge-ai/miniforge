<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Architecture Diagrams — As-Built and Target

## Launch coordinator (approved design)

1. [Who holds the key?](launch-coordinator.svg) separates the local launch queue from the shared run lock.
2. [What if STOP and SEND arrive together?](launch-stop-order.svg) follows both orderings and a storage outage.

See the [design and race checks](../launch-coordinator.md) and [The Last Paper Star](../explainers/the-last-paper-star.html).

## Attested workflow identity

These panels illustrate the [proposed contract](https://github.com/miniforge-ai/miniforge/pull/2859).
The [operator decision](https://github.com/miniforge-ai/miniforge/issues/2911#issuecomment-7677587774)
sets governed as the default. It supersedes the draft allowance for a deployment to default to local.

1. [What happens if you leave out the mode?](workflow-resume.svg) compares a governed restart on `611477651` with the
  proposed checks.
2. [Who can start the next action?](workflow-authority.svg) shows what the controller signs once and what it verifies at
  every dispatch.
3. [Which attempt did the work?](workflow-evidence.svg) follows the handoff behind event 17 in the [v1 example](https://github.com/miniforge-ai/miniforge/blob/099444c5e910ec45a8b14ee30f37e33f5596ffaf/specs/examples/workflow-run-identity-v1.edn).

## System overview

Two suites, one palette and legend (legend on panel A1). Solid
strokes mean the thing exists and works; dashed means partial or
scaffold; dotted means spec-only. Panel T3 compares the two architectures.
It also lists contradictions found in design reviews.

**As-built** (what the code does today):

1. [A1 — The Polylith estate](a1-estate.svg) — bases, component
   subsystems, deployable projects, consumers (thesium via
   `bb-utils`/`messages`, miniforge-control via `contracts/`).
2. [A2 — The core loop](a2-core-loop.svg) traces the path from spec to PR.
   Work-spec kanban → workflow FSM → DAG orchestrator → phase
   interceptors → agents → LLM backends → gates/evidence →
   release/PR, with the stage → namespace mapping.
3. [A3 — Persistence & integrations](a3-data-integrations.svg) —
   `~/.miniforge`, repo `.miniforge/`, `work/`, `contracts/` golden
   fixtures, event-stream archive, R2 harvest; LLM backends,
   `gh`/git, OCI runtimes, MCP surfaces, ETL connectors.

**Target** (what the specs design; sources: product-vision,
N-specs + deltas, fleet specs, deployment/licensing model):

1. [T1 — Five planes & deployment shapes](t1-five-planes.svg) —
   OSS factory engine, operator console, Fleet
   coordination/governance, Data Foundry, eval seam
   (workbench-contract + minibench); workstation/CI vs on-prem k8s
   vs standalone-product shapes.
2. [T2 — Run hierarchy, loops, governance](t2-runs-loops.svg) —
   Spec → MiniforgeRun → WorkflowRun DAG → TaskNode/AgentSession;
   inner/outer/meta loops; the FSM roster; policy packs → gates →
   evidence; the intervention round-trip.
3. [T3 — Built-vs-unbuilt delta & contradiction register](t3-delta.svg)
   — spec-by-spec completion, subsystem status board, and the nine
   recorded contradictions/risks from the design and governance
   reviews.

Diagrams follow the same conventions as
`thesium-career/docs/architecture/diagrams/` (house draw.io style:
zone bands, pale typed fills, labeled color-coded edges).
