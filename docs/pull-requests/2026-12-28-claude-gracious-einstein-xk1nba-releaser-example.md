<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the releaser prompt's example PR description has the required sections

## Overview

The releaser prompt's output-format example now shows a PR description with `## Summary`, `## Why` and
`## Test plan`, the three sections its guidelines require, in that order. It showed `## Summary`, `## Changes` and
`## Testing`.

## Motivation

`agent/resources/prompts/releaser.edn` gives the agent two instructions on the PR description's shape. The output
format's example artifact showed Summary, Changes and Testing. The PR-description guideline requires Summary, Why and
Test plan, and since #3586 tells the agent not to add a `## Files Changed` section. An agent copying the example
writes sections the guideline rejects, and a `## Changes` list can repeat the files list the release executor
appends.

## Changes in Detail

1. `prompts/releaser.edn` (version 1.2.0): the first example's `:release/pr-description` has the three required
   headings, each with a one-line placeholder in the guideline's terms. The second example in the Release Output
   section, `"## Summary\n..."`, is elided and does not show any other sections, so it is unchanged.
2. `prompts_test/test-releaser-example-description-has-the-required-sections`: reads the first example's PR
   description from the loaded prompt and asserts its headings are `["Summary" "Why" "Test plan"]`.

`releaser_test`'s `valid-release-artifact` fixture still has a `## Changes` heading. It feeds the validation,
`release-summary` and repair tests; none of them reads the description's sections (repair only fills a blank one), so
it is left as it is.

## Testing Plan

- On `main`'s prompt the new test fails: it finds `["Summary" "Changes" "Testing"]`. With the fix, `prompts_test`
  and `releaser_test` pass: 22 tests, 83 assertions.

## Deployment Plan

Merge after the four merge gates pass. The next release-phase run uses the corrected example.

## Related Issues/PRs

- #3586: dropped `## Files Changed` from the prompt's guideline and noted this example; its doc points here.

## Checklist

- [x] Regression test fails on `main` and passes with the fix
- [x] Prompt version bumped (1.1.0 → 1.2.0)
- [x] No stratum override
