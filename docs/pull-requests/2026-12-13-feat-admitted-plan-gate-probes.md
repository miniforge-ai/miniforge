<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: probe admission, single stages and refusals for the admitted-plan gate

## Layer

Test code: the ETL base's qualification scenarios.

## Overview

The admitted-plan gate (#2435) runs one plan three ways. Some acceptance rows ask what those runs cannot show. What
does admission refuse? How does one stage end on its own? What does a worker do with a plan it cannot run? These
probes answer that, each as plain data. The PR after this one judges the answers and registers the gate.

## Motivation

Split from the criteria to keep each PR under the 600-line budget.

## Changes in Detail

In `bases/etl/test/ai/miniforge/etl/qualification/`:

1. `admitted-plan-faults`: what the gate injects, as data its report can hash. They are a request that reuses the key
   with other inputs, six edits to the plan's JSON and two requests no worker can run. Five single-stage cases each
   name the outcome they must have. Two of the JSON edits hold a form that `clojure.core/read-string` would run as it
   reads it. The form sets a system property, so a decoder that runs it is seen.
2. `admitted-plan-probes`:
   1. `admission` admits the request, admits it again and with other inputs, and decodes each altered JSON.
   2. `stage-outcomes` runs each stage case with `execute-stage`. A failing source throws a given anomaly category.
   3. `spawned-again` binds the plan twice, as a restarted worker would, and runs the spawning stage each time.
   4. `refusals` submits each request no worker can run and records problems, connector calls and the output file.
3. `admitted-plan-workspace`:
   1. `run-pack-on` runs a pack through `etl.runner/run-pack` on a named execution backend.
   2. `temporal-mentions` reads the plan and stage bricks, the ETL base, the Babashka ETL runner and the Babashka
      entry points. It names any file that mentions `io.temporal` or `temporal-sdk`.

## Testing Plan

1. `admitted-plan-probes-test`, each test under 60 ms:
   1. Admission: the same plan again, a conflict for other inputs, all six altered JSON texts refused, and the code in
      two of them not run.
   2. Each stage case ends with its expected outcome, rejected count, artifacts and connector calls.
   3. Two attempts at the spawning stage give the two derived child ids.
   4. Each refused request is admitted, then refused with no connector call, no run and no file.
   5. A pack runs and publishes on `:local`; on `:remote` it is refused as `:unsupported`, with nothing published.
   6. The Temporal scan names a file that imports the SDK, not one that says "temporal order", and gives a missing
      path 0 files.
2. Mutations of the product code, judged by the gate in the next PR. Making either `clojure.edn` read in the plan
   decoder `clojure.core/read-string` sets the property and fails the gate. An earlier version of the probe missed
   this: it put the form inside a string value, which no reader runs.

## Deployment Plan

None. Test code only.

## Related Issues/PRs

Gate evidence for #2435 (tracker #2421). Stacked on the PR that adds the runs.

## Checklist

- [x] Each probe returns plain data.
- [x] Faults and the outcome each must have are data, not code.
- [x] A path the Temporal scan cannot find has 0 files, so it cannot read as clean.
