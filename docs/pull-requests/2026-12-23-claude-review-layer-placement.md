<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): reviewer leaves layer placement to the lint gate

## Overview

The reviewer prompt now tells the reviewer not to block on which layer a
Clojure def sits in, or on whether a heading label or docstring describes that
layer. The `:lint` gate runs stratum-lint with `--fix`, which decides layers
from same-file call depth. The reviewer still blocks on a def that calls one
in a higher layer of its file, and on a file with more than three layers.

## Motivation

Two checks disagreed on what a layer is. The reviewer read rule 210's text,
which describes Layer 0 as pure helpers, and blocked when a stateful def sat at
Layer 0 or a pure def sat above it. The `:lint` gate runs `bb
lint:stratum-files`, whose `--fix` assigns each def the depth of its same-file
references and regroups defs under regenerated headings. Any placement the
reviewer asked for was rewritten by the gate on the next implement round, so
the same blocker came back every review.

In one miniforge dogfood run, a task's review raised the same layer blocker
in four rounds in a row and the task ended at its redirect limit. The maintainer
decided the tool's definition wins: the reviewer should not block on placement
the gate already checks. A matching change to rule 210's wording is proposed
separately in the standards repository.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | Standards-enforcement section: layer placement, purity-by-layer and heading or docstring labels are not blocking; a docstring that misdescribes its def's layer is a `:nit`; upward calls and the three-layer budget still block |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | The reviewer prompt carries both halves of that rule |
| `docs/pull-requests/2026-12-23-claude-review-layer-placement.md` | This doc |

## Testing Plan

- `prompts_test.clj` passes, including the new test.
- clj-kondo and stratum-lint pass on the changed test file.

## Deployment Plan

None. The change takes effect on the next review.

## Related Issues/PRs

- Rule 210 (`languages/clojure`) wording that defines a layer by same-file
  call depth, proposed for miniforge-standards.

## Checklist

- [x] Placement the lint gate rewrites is not a review blocker
- [x] Upward calls and the layer budget still block
- [x] Prompt test covers both
