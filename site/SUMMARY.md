<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Miniforge improvement catalog

Updated 2026-12-03T21:12:16+00:00

17 mechanism cards; 5 suggestions for direct review.

## 1. Rank repository context using symbol-reference graphs

Potentially rank repository context by relevance to an editing task.

On a labeled set of repository questions, compare existing map ordering with symbol-graph ordering under the same token budget; include unsupported languages and ambiguous symbols.

## 2. Turn lint failures into contextual repair feedback

Potentially make repair feedback easier to act on by pairing diagnostics with nearby source.

Feed representative lint diagnostics into a phase prompt fixture and compare repair outcomes with raw diagnostics; test unmatched formats, missing files and tool errors.

## 3. Surface file-specific lessons before edits

File-specific prior lessons could reach agents at the point of editing.

Use fixture edit paths and event histories to test relevant and irrelevant matches, suppression resets, empty histories and malicious lesson text; compare prompt usefulness against the existing addendum.

## 4. Parallel dataset evaluation with per-example results

A repeatable workflow regression harness could retain per-example outcomes alongside aggregate scores.

Run a small fixed, side-effect-free workflow fixture sequentially and with bounded parallelism; compare per-example results and aggregates, including failures and an empty dataset.

## 5. Configurable freshness warning and failure windows

Separate freshness warning and failure windows could expose stale dataset artifacts.

Evaluate fixture artifacts at times below, at and above both thresholds, including missing timestamps and no artifacts; verify warnings and failures remain distinct and empty collections retain their existing meaning.

