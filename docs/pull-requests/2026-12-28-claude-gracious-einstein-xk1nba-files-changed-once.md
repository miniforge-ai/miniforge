<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): list the changed files once when the agent wrote the PR description

## Overview

The releaser prompt no longer asks the agent's PR description for a `## Files Changed` section; the release
executor's list, built from every code artifact, is the only one. The committed PR doc also stops putting a
description that opens with `## Summary` under a second `## Summary` heading. The PR body renderer is unchanged.

## Motivation

The releaser prompt (`agent/resources/prompts/releaser.edn`) required the agent's `:release/pr-description` to hold
`## Summary`, `## Why`, `## Files Changed` and `## Test plan`. Two renderers in `release-executor/core.clj` take
that description and add their own sections:

1. `render-pr-body-fallback` writes the PR body the agent's PRs get (#3445). It keeps a description that opens with
   `## Summary` as it is, then appends `## Files Changed` from the code artifacts. The body listed the files twice.
2. `render-pr-doc-full` writes the committed `docs/pull-requests/` file. It always wrote `## Summary` before the
   description and appended `## Files Changed`. The doc had both headings twice.

The two lists are not equivalent: `metadata/invoke-releaser` gives the agent only the first code artifact, while
`format-files-changed` lists the files of every artifact. With several artifacts, the agent's list misses files, so
the executor's list is the one to keep.

## Changes in Detail

1. `prompts/releaser.edn` (version 1.1.0): the PR description has three sections, Summary, Why and Test plan. The
   prompt says not to add a `## Files Changed` section, because the release executor appends the list from every code
   artifact.
2. `core.clj`: `summary-section` replaces `looks-like-structured-pr-body?`, which only `render-pr-body-fallback`
   called. It returns the description as it is when it opens with `## Summary`, else the description under that
   heading. `render-pr-body-fallback` gives the same output as before; `render-pr-doc-full` now uses it too, which
   removes the doc's second `## Summary`. The helper calls nothing in the file, so `core.clj` keeps its 3 layers.

The agent's list gave each file's role; that is dropped with the section. The Summary and Why sections carry the
change's intent.

The first version of this PR kept the agent's list and dropped the executor's whenever the description had a
`## Files Changed` heading. Copilot's review found that this loses the files of every artifact after the first, and
that the heading check also matched headings inside fenced or indented examples. Nothing in the renderers now reads
the description's headings apart from the leading `## Summary`. An agent that writes a files section despite the
prompt still gives a second list; `prompts_test` pins the instruction.

## Seen while tracing, not changed

- Both renderers write their headings as raw strings rather than through the message catalog (rule 050), while the
  fallback metadata's body uses `:pr/*-section` keys. That predates this change and covers every heading in both
  renderers.
- The releaser prompt's output-format example still shows a description with `## Summary`, `## Changes` and
  `## Testing`, which differs from the sections its guidelines require. Fixed later; see
  `2026-12-28-claude-gracious-einstein-xk1nba-releaser-example.md`.

## Testing Plan

- `core_pipeline_test/test-pr-body-lists-every-artifacts-files-once`: with a description in the prompt's shape and two
  code artifacts, the PR body has one `## Summary` and one `## Files Changed` heading, listing both artifacts' files.
- `core_pipeline_test/test-pr-doc-keeps-the-agents-summary-once`: the committed doc has one `## Summary` and one
  `## Files Changed` heading, lists both artifacts' files and keeps `## Why`.
- `prompts_test/test-releaser-prompt-leaves-the-files-list-to-the-executor`: the prompt's template has no
  `## Files Changed` heading and says the executor appends the list.
- On `main`'s `core.clj` and `releaser.edn`, these tests fail 3 assertions (two `## Summary` headings in the doc, and
  both prompt assertions). With the fix, `core_pipeline_test`, `pr_body_test`, `step_update_pr_body_test` and
  `prompts_test` pass: 98 tests, 265 assertions.
- Scratch comparison of `main`'s and this branch's renderers: 28 renders were byte-identical. They covered PR bodies
  for plain, blank and missing descriptions and one that opens with `## Summary`, and docs for descriptions that do
  not open with `## Summary`, each with and without files, reviews and test results.

## Deployment Plan

Merge after the four merge gates pass. The next agent-written release shows one files list, from every artifact, in
the PR and its doc.

## Related Issues/PRs

- #3445: pins the review section in agent-written PR bodies; its doc noted this duplicate and now points here.

## Checklist

- [x] Regression tests fail on `main` and pass with the fix
- [x] PR body output unchanged for every description (28 renders compared); PR doc changes only for descriptions
      that open with `## Summary`
- [x] No stratum override; `core.clj` stays at 3 layers
