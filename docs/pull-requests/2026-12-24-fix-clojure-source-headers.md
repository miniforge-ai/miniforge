<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: give 32 Clojure and Babashka sources the project header

## Overview

Rule 810 (`project/header-copyright`) gives the header and copyright
owner the project's sources carry; 5099 Clojure files under
`components/`, `bases/` and `projects/` have it on main (d4ce04d7fa).
72 do not: 25 carry a short block that attributes copyright to
`miniforge.ai`, which 810 lists as invalid, and 47 have no header.

This PR gives 28 of them the 17-line header the others use, the same
text as `bases/cli/.../app_config.clj`: 15 of the short blocks are
replaced, and 13 files get the header before their `ns` form. Only
header comment lines change.

The other 44 wait, listed below.

Outside those directories, 14 more `.clj` and `.bb` files lack the
header. The four Babashka scripts get it here, after their shebang
line. Four `.clj` files wait for the same reason as the 44. Six are
vendored, under `.clj-kondo/`, and are left as they are.

## Motivation

810's globs cover Markdown only today, so nothing reports these files.
The header names the owner and the license on every source.

## Changes in Detail

1. 15 files: the 13-line `Copyright 2025 miniforge.ai` block becomes the
   17-line header. Its license lines are the header's last 12, so each
   diff replaces one line with five.
2. 13 files: the header is added before line 1.
3. Four `.bb` scripts: the header is added after the `#!/usr/bin/env bb`
   line, with a blank line before the script's own opening comment. The
   hook's stratum and clj-kondo steps read `.clj`, `.cljc`, `.cljs` and
   `.edn` files only.
4. Every changed line starts with `;;`, apart from those four blank
   lines. No file had generated, vendored or third-party code: all 72
   are `ai.miniforge` namespaces added by commits in this repository,
   and the four scripts are this repository's own.

The four scripts:

1. `scripts/generate-test-workflow-for-phases.bb`
2. `scripts/refresh-cost-table-test.bb`
3. `scripts/test-changed-bricks.bb`
4. `tools/strata_audit.bb`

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

Outside `components/`, `bases/` and `projects/`, autofix would also
change these 4 files:

1. `dev/test.clj`
2. `eval/policy-fidelity/cost_model.clj`
3. `eval/policy-fidelity/run.clj`
4. `examples/demo-polyglot-repo/src/core.clj`

### Excluded: vendored

These 6 files under `.clj-kondo/` come from other projects: clj-kondo's
exported library configs, and the slingshot hook, which its header says
is copied from the clj-kondo/configs repository. They keep their own
text.

1. `.clj-kondo/hooks/slingshot/try_plus.clj`
2. `.clj-kondo/imports/babashka/sci/sci/core.clj`
3. `.clj-kondo/imports/hiccup/hiccup/hiccup/hooks.clj`
4. `.clj-kondo/imports/http-kit/http-kit/httpkit/with_channel.clj`
5. `.clj-kondo/imports/potemkin/potemkin/potemkin/namespaces.clj`
6. `.clj-kondo/imports/taoensso/encore/taoensso/encore.clj`

## Testing Plan

1. Files with no `;; Copyright 2025-2026 Christopher Lester` line, over
   the `.clj` and `.cljc` files in `components/`, `bases/` and
   `projects/`: 72 on main, 44 on this branch, exactly the 44 listed
   above. A search for the name alone finds 71 on main:
   `release_executor/core.clj` holds it in a string, the PR doc header
   it writes, but has no header of its own.
2. Every changed file read with edamame (`:read-eval false`), main
   against this branch: the same multiset of top-level forms, with
   regexes, auto gensyms, reader conditionals, tagged literals and
   non-position metadata compared. 27 files, 284 forms, 0 different, before
   `release_executor/core.clj` was added. That file below its new 17
   lines is byte for byte the same as on main. A
   copy with a changed `:stratum` label, a renamed `defn` and an added
   form gave 3 files different, so the comparison sees such changes.
3. `bb lint:stratum-files` over the 28 files exits 0 and changes none
   of them.
4. clj-kondo reports nothing on the 28 files.
5. Files with no header line, over every `.clj`, `.cljc` and `.bb`
   file on this branch: 54, the 44, the 4 waiting files outside them,
   and the 6 vendored ones.
6. The four scripts read with edamame, before and after: the same
   number of top-level forms and the same printed forms in each.
7. `bb lint:stratum-files` on the four waiting `.clj` files with the
   header added changed all four, so they were restored.

## Deployment Plan

Comments only.

## Related Issues/PRs

1. #3378 (merged): the 810 header for 26 PR docs.

## Checklist

1. [x] Only header comment lines change.
2. [x] stratum-lint passes on the changed files without warn mode.
3. [x] No generated, vendored or third-party file gets the header.
