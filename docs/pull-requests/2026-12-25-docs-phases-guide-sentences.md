<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(user-guide): split the long sentences in the phases guide

## Overview

Seven long sentences in `docs/user-guide/phases.md` are now shorter ones. The
guide says the same things as before.

## Motivation

The repo's prose check fails any staged Markdown file with a sentence over 25
words. This guide had seven, so any edit to it had to reword all of them.
[#3423](https://github.com/miniforge-ai/miniforge/pull/3423) adds a section on
verify and carried that rewording, about 38 lines that have nothing to do with
verify. This PR lands it on its own.

## Changes in Detail

1. The rate-limit item, the redirect limit, and the list on what a run does
   after a DAG: long sentences are split.
2. The two long sentences on when verify is skipped, new in
   [#3400](https://github.com/miniforge-ai/miniforge/pull/3400), are split.

## Testing Plan

1. `plainspeak` and `markdownlint` pass on the file. `plainspeak` listed seven
   long sentences before.
2. Each changed sentence was read against the old one for a change in meaning.

## Deployment Plan

No deployment steps. Only a guide changes.

## Related Issues/PRs

[#3423](https://github.com/miniforge-ai/miniforge/pull/3423) gets under its size
limit with this.

## Checklist

1. No sentence says something new, and none was dropped.
2. The prose and Markdown checks pass.
