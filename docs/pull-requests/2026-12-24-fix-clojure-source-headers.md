<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: give 27 Clojure sources the project header

## Overview

Rule 810 (`project/header-copyright`) gives the header and copyright
owner the project's sources carry; 4969 Clojure files under
`components/`, `bases/` and `projects/` have it. 71 do not: 25 carry a
short block that attributes copyright to `miniforge.ai`, which 810
lists as invalid, and 46 have no header.

This PR gives 27 of them the 17-line header the others use, the same
text as `bases/cli/.../app_config.clj`: 15 of the short blocks are
replaced, and 12 files get the header before their `ns` form. Only
header comment lines change.

The other 44 wait, listed below.

## Motivation

810's globs cover Markdown only today, so nothing reports these files.
The header names the owner and the license on every source.

## Changes in Detail

1. 15 files: the 13-line `Copyright 2025 miniforge.ai` block becomes the
   17-line header. Its license lines are the header's last 12, so each
   diff replaces one line with five.
2. 12 files: the header is added before line 1.
3. Every changed line starts with `;;`. No file had generated, vendored
   or third-party code: all 71 are `ai.miniforge` namespaces added by
   commits in this repository.

### The 44 files that wait

The pre-commit hook's stratum step (`lint/stratum-staged`) runs
stratum-lint's autofix on every staged Clojure file, including one
whose diff changes only comments. On these 44 files that step would
change code lines, or fail the commit, so a header-only change cannot
pass it. Each gets the header when its stratum work lands.

Over the layer budget after autofix (SL003), 17 files:

1. `components/dataset-schema/src/ai/miniforge/dataset_schema/core.clj` (5 layers)
2. `components/dataset/src/ai/miniforge/dataset/core.clj` (4 layers)
3. `components/pipeline-pack/src/ai/miniforge/pipeline_pack/loader.clj` (7 layers)
4. `components/pipeline-pack/src/ai/miniforge/pipeline_pack/schema.clj` (4 layers)
5. `components/policy-calibration/src/ai/miniforge/policy_calibration/core.clj` (5 layers)
6. `components/policy-calibration/src/ai/miniforge/policy_calibration/gate_check.clj` (4 layers)
7. `components/policy-calibration/src/ai/miniforge/policy_calibration/judge.clj` (5 layers)
8. `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_budget.clj` (4 layers)
9. `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_config.clj` (6 layers)
10. `components/web-dashboard/src/ai/miniforge/web_dashboard/server/auth.clj` (4 layers)
11. `components/web-dashboard/src/ai/miniforge/web_dashboard/server/filters.clj` (5 layers)
12. `components/web-dashboard/src/ai/miniforge/web_dashboard/server/websocket.clj` (4 layers)
13. `components/web-dashboard/src/ai/miniforge/web_dashboard/views.clj` (7 layers)
14. `components/web-dashboard/src/ai/miniforge/web_dashboard/views/dag.clj` (7 layers)
15. `components/web-dashboard/src/ai/miniforge/web_dashboard/views/evidence.clj` (4 layers)
16. `components/web-dashboard/src/ai/miniforge/web_dashboard/views/workflows.clj` (6 layers)
17. `components/workflow/src/ai/miniforge/workflow/observe_phase.clj` (5 layers)

Autofix would add `:stratum` labels or Layer headings, 27 files:

1. `components/connector/src/ai/miniforge/connector/core.clj`
2. `components/connector/src/ai/miniforge/connector/cursor.clj`
3. `components/connector/src/ai/miniforge/connector/handles.clj`
4. `components/connector/src/ai/miniforge/connector/messages.clj`
5. `components/connector/src/ai/miniforge/connector/retry.clj`
6. `components/connector/src/ai/miniforge/connector/state.clj`
7. `components/data-quality/src/ai/miniforge/data_quality/messages.clj`
8. `components/data-quality/src/ai/miniforge/data_quality/result.clj`
9. `components/dataset-schema/src/ai/miniforge/dataset_schema/evolution.clj`
10. `components/dataset-schema/src/ai/miniforge/dataset_schema/field_types.clj`
11. `components/dataset-schema/src/ai/miniforge/dataset_schema/interface.clj`
12. `components/dataset-schema/src/ai/miniforge/dataset_schema/messages.clj`
13. `components/dataset/src/ai/miniforge/dataset/artifact_bridge.clj`
14. `components/dataset/src/ai/miniforge/dataset/interface.clj`
15. `components/dataset/src/ai/miniforge/dataset/messages.clj`
16. `components/dataset/src/ai/miniforge/dataset/partition.clj`
17. `components/dataset/src/ai/miniforge/dataset/version.clj`
18. `components/pipeline-config/src/ai/miniforge/pipeline_config/loader.clj`
19. `components/pipeline-pack-store/src/ai/miniforge/pipeline_pack_store/protocol.clj`
20. `components/pipeline-pack-store/src/ai/miniforge/pipeline_pack_store/schema.clj`
21. `components/pipeline-runner/src/ai/miniforge/pipeline_runner/messages.clj`
22. `components/pipeline-runner/src/ai/miniforge/pipeline_runner/transforms.clj`
23. `components/pipeline/src/ai/miniforge/pipeline/dag.clj`
24. `components/pipeline/src/ai/miniforge/pipeline/messages.clj`
25. `components/pipeline/src/ai/miniforge/pipeline/stage.clj`
26. `components/policy-calibration/src/ai/miniforge/policy_calibration/interface.clj`
27. `components/policy-calibration/src/ai/miniforge/policy_calibration/runner.clj`

## Testing Plan

1. `git grep -L 'Christopher Lester'` over the `.clj` and `.cljc` files
   in `components/`, `bases/` and `projects/`: 71 on main, 44 on this
   branch, exactly the 44 listed above.
2. Every changed file read with edamame (`:read-eval false`), main
   against this branch: the same multiset of top-level forms, with
   regexes, auto gensyms, reader conditionals, tagged literals and
   non-position metadata compared. 27 files, 284 forms, 0 different. A
   copy with a changed `:stratum` label, a renamed `defn` and an added
   form gave 3 files different, so the comparison sees such changes.
3. `bb lint:stratum-files` over the 27 files exits 0 and changes none
   of them.
4. clj-kondo reports nothing on the 27 files.

## Deployment Plan

Comments only.

## Related Issues/PRs

1. `docs/pr-doc-headers`: the 810 header for 26 PR docs.

## Checklist

1. [x] Only header comment lines change.
2. [x] stratum-lint passes on the changed files without warn mode.
3. [x] No generated or third-party file gets the header.
