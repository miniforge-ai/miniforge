<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: get the connector files ready for receipts

## Layer

1. `connector` and `connector-file`: formatting only.
2. `connector-pipeline-output`: one write function in place of two.

## Overview

The next PR changes what a sink returns. This one first does the work the commit hook asks for in the files that PR
edits. Its diff then shows only the change of contract.

## Motivation

Preparation for #2423. The hook adds stratum metadata to every Clojure file in a commit, and it refuses a file with more
than three layers. In one PR with the receipts, that would hide the real change and pass the size limit.

## Changes in Detail

1. Five files get `^{:stratum n}` metadata and layer headings from `stratum-lint --fix`, and three of them the copyright
   header. The fix also moves forms so that each stands below what it uses. No form changes otherwise.
2. `connector-pipeline-output` had one function for a single dataset and one for several. They differed only in the
   files written for each dataset. `do-publish` now does both, and the namespace has three layers, down from four.

## Testing Plan

The existing tests of the three components pass. They cover a publish with one dataset and with several.

## Deployment Plan

None. Behavior is the same.

## Related Issues/PRs

Preparation for #2423 (tracker #2421). The sink receipts PR follows on top.

## Checklist

- [x] No change to what a connector returns.
- [x] Both write paths of the pipeline-output sink are covered by tests.
