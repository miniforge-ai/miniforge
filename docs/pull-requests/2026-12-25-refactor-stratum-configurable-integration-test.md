<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(test): group the configurable workflow tests by layer

## Overview

`configurable_integration_test.clj` now has layer headings and `:stratum`
metadata. No test changes.

## Motivation

The file had neither, so the pre-commit autofix rewrites all of it on the next
edit. A one-line change to it in
[#3423](https://github.com/miniforge-ai/miniforge/pull/3423) became 154 changed
lines and put that PR over its size limit. This PR lands the rewrite on its own.

## Changes in Detail

1. `stratum-lint --fix` added the layer headings and the `:stratum` metadata.
2. It moved the three tests that use nothing else in the file up into Layer 0.

Nothing was edited by hand.

## Testing Plan

1. A script read every top-level form before and after. Both versions have the
   same 14 forms, and `:stratum` is the only metadata added.
2. The file's tests pass when another integration test loads verify first, as
   in `bb test:integration`. Run alone, one test fails, and it does so on
   `main` too: it looks up `verify/run-tests!` without loading that namespace.

## Deployment Plan

No deployment steps. Only a test file changes.

## Related Issues/PRs

[#3423](https://github.com/miniforge-ai/miniforge/pull/3423) needs this first.

## Checklist

1. The diff holds only the autofix's own changes.
2. The forms are the same before and after.
3. The file's tests give the same results as before.
