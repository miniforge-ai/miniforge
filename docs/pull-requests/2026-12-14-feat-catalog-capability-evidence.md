<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(catalog): search the public target for existing capabilities

## Overview

Rank symbol and dependency evidence before choosing files for product assessment.

## Motivation

Airflow cycle detection was recommended after inspecting graph helpers alone. Miniforge already has iterative cycle
detection in its Kahn implementation.

## Changes in detail

Match card vocabulary to public Clojure definitions and references. Keep the final source review bounded and defer
uncertain gaps. Inspect matching definitions and references within the excerpt budget. Keep EDN and other
implementation files eligible for inspection and validate anchors against full files.
Record coverage for each idea. Withhold recommendations until every match has been inspected or
explicitly ruled out with a reason.

## Testing plan

Replay the published cards against their target revision. Exercise partial evidence, misleading citations and public
snapshot checks. Including auto-resolved keywords and dotted namespaces changed the top three paths or their order for
nine of the 21 historical cards. Kahn still ranked first for cycle detection. This replay measures retrieval coverage
only. Ranking quality still needs review on new cards.

## Deployment plan

The next refresh records search coverage alongside assessment evidence.

## Related work

Base branch is `main`. Independent assessment change for #2573.

## Checklist

- [ ] Verify CI and resolve review threads on the current head.
