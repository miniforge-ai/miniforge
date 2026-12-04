<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Collect pinned OSS evidence

## Overview

Collect public OSS source files with revision and license evidence.

## Motivation

Discovery needs a bounded source funnel before it can extract useful ideas.

## Changes in Detail

Use GitHub metadata to admit sources before fetching code. Rotate new candidates
with previously admitted sources. Resolve card citations against captured files.

## Testing Plan

Run offline collection tests and repository pre-commit checks.

## Deployment Plan

Land the collector first. The model worker and published catalog follow.
