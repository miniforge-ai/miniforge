<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Architecture explainers (ELI9)

Plain-language companion stories to the diagram suites in
[`../diagrams/`](../diagrams/). One shared world (robots, doorkeepers,
stickers, passes) across repos; the tenancy/routing stories live in
`thesium-career/docs/architecture/explainers/`.

1. [`the-fort-building-robots.html`](the-fort-building-robots.html) —
   the main Miniforge architecture: the garage board (work kanban),
   the wiggle test (gates), the two notebooks (evidence bundles +
   event stream), the porch (operator console). Grown-up translation
   table at the end.
2. [The Moon That Nearly Had Two Noses](the-moon-with-two-noses.html) —
   Pip and Dot take turns painting the moon. The dragon team paints next door.
   Each robot needs a current pass, and each painting job gets its own booth.
   See the [workflow identity diagrams](../diagrams/README.md#attested-workflow-identity).
3. [The Last Paper Star](the-last-paper-star.html) — The red button stops the silver star.
   Why does Bea’s gold star keep flying?
   See the [launch coordinator design](../launch-coordinator.md).

These files are CANONICAL here and projected to
`https://miniforge.ai/architectures/` by
`miniforge-ai/miniforge-website` — its `sync-content.yml` pulls them
on merge (via `notify-website.yml` dispatch) or daily. Edit here,
never on the website repo. The story doubles as the simplicity
invariant: if a change to the architecture cannot be told in the
story, the change is suspect.
