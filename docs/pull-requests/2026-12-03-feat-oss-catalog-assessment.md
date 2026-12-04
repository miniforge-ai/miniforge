<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Extract and assess OSS ideas

## Overview

Extract source-grounded cards and compare them with public Miniforge code.

## Motivation

Useful suggestions need implementation evidence and a product integration point.

## Changes in Detail

Use bounded OpenRouter requests with response checkpoints. Validate JSON output
and source anchors. Keep the public catalog apart from product assessments.
Rank at most five suggestions and propose an adoption experiment for each.

## Testing Plan

Run model boundary tests and repository pre-commit checks.

## Deployment Plan

Depends on the catalog acquisition change. Publication follows this worker.
