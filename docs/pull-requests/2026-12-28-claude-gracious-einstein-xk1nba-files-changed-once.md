<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): list the changed files once when the agent wrote the PR description

## Overview

When the releaser agent's PR description has its own `## Files Changed` section, the PR body and the committed PR doc
no longer add a second one. The committed PR doc also stops putting the agent's description under a second
`## Summary` heading. Other descriptions render as before.

## Motivation

The releaser prompt (`agent/resources/prompts/releaser.edn`) requires the agent's `:release/pr-description` to hold
`## Summary`, `## Why`, `## Files Changed` and `## Test plan`. Two renderers in `release-executor/core.clj` take
that description and add their own sections:

1. `render-pr-body-fallback` writes the PR body the agent's PRs get (#3445). It kept the description as it is when it
   opens with `## Summary`, then always appended `## Files Changed` from the code artifacts. The body listed the
   files twice.
2. `render-pr-doc-full` writes the committed `docs/pull-requests/` file. It always wrote `## Summary` before the
   description and always appended `## Files Changed`. The doc had both headings twice.

The fallback metadata (`metadata/fallback-release-metadata`) gives a one-line description with no headings, so its
PRs were not affected.

## Changes in Detail

1. `core.clj`: `summary-section` replaces `looks-like-structured-pr-body?`, which only `render-pr-body-fallback` called.
   It returns the description as it is when it opens with `## Summary`, else the description under that heading. Both
   renderers use it.
2. `core.clj`: new `files-section`. It returns the `## Files Changed` section from the code artifacts, or nil when the
   description already has a `## Files Changed` heading or the file list is blank. Both renderers use it.
3. Both helpers are Layer 0 and call nothing in the file, so the renderers stay at Layer 1 and `core.clj` keeps its
   3 layers.

The agent's list is kept rather than the renderer's: the prompt asks the agent to give each file's role, and the
agent builds the list from the same `:code/files` the renderer reads (`releaser/input->text`).

## Seen while tracing, not changed

Both renderers write their headings as raw strings rather than through the message catalog (rule 050), while the
fallback metadata's body uses `:pr/*-section` keys. That predates this change and covers every heading in both
renderers, so it is left for a separate cleanup.

## Testing Plan

- `core_pipeline_test/test-pr-body-lists-the-agents-files-once`: with a description in the prompt's shape, the PR body
  has one `## Files Changed` heading, and it holds the agent's line for the file.
- `core_pipeline_test/test-pr-doc-keeps-the-agents-summary-and-files-once`: the committed doc has one `## Summary` and
  one `## Files Changed` heading, and keeps `## Why`.
- On `main`'s `core.clj`, the two tests fail 3 assertions (2 headings where 1 is expected). With the fix,
  `core_pipeline_test`, `pr_body_test` and `step_update_pr_body_test` pass: 86 tests, 214 assertions.
- Scratch comparison of `main`'s and this branch's renderers: 28 renders were byte-identical. They covered PR bodies
  for plain, blank and missing descriptions and one that opens with `## Summary` but has no files list, and docs for
  descriptions that do not open with `## Summary`, each with and without files, reviews and test results.

## Deployment Plan

Merge after the four merge gates pass. The next agent-written release shows one files list in the PR and its doc.

## Related Issues/PRs

- #3445: pins the review section in agent-written PR bodies; its doc noted this duplicate and now points here.

## Checklist

- [x] Regression tests fail on `main` and pass with the fix
- [x] Descriptions without these headings render byte-for-byte as before (28 renders compared)
- [x] No stratum override; `core.clj` stays at 3 layers
