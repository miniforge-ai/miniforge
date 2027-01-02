<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tui-views): keep selected workflow evidence visible

## Overview

API surface class 1. Scroll the registered evidence tree just far enough
to keep its selected row in view. Preserve chat and other tree behavior.

## Motivation

On a short terminal, selecting a workflow later in the list highlighted
nothing. The evidence renderer always started at the first row.

## Changes in Detail

Break the interpreter cycle by giving the split and box renderers a child
renderer. Share the two split paths and separate pure widget options from
the interpreter. Retain the footer height rule and the existing screen
registry. Use the actual inner height for the evidence viewport, bounded
by the number of projected rows. Chat keeps its own offset and bottom pin.

## Testing Plan

Render the registered screen in an eight-row terminal. Check highlighted
text for the first, last and middle workflows. Exercise chat pinning,
manual scrolling and pane focus as well as the existing screen suites.

## Deployment Plan

No configuration, data, permissions or provider changes. This changes
presentation only. Search confirmation is a separate update.

## Related Issues/PRs

N5 §3.2.6 and N7 §3.2. Prerequisite for
[workflow evidence search](https://github.com/miniforge-ai/miniforge/pull/3841).

## Checklist

- [x] Reproduce missing highlights below the fold.
- [x] Run existing screen tests on the isolated interpreter refactor.
- [ ] Pass the expanded suite, hosted checks and both reviews.
