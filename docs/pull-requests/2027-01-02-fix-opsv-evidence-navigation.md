<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tui-views): bound evidence navigation by the displayed rows

## Overview

API surface class 1. Down and bottom now use the same evidence projection
that the terminal renders.

## Motivation

Three workflows produce six rows. Moving down from row two reset the
cursor to zero. A workflow filter can also survive entry into detail.
It counts workflows, not the evidence rows on screen.

## Changes in Detail

Count evidence rows before applying list filters. Keep the existing
bounds for other views. Move workflow context into its own namespace
to bring navigation within three layers. Use the model defaults, keep
the selected row ID authoritative and share sibling lookup in both
directions. Use the existing refresh message.

## Testing Plan

Check both Down and j, the final row, empty and filtered views, workflow
snapshots, sibling boundaries, PR navigation and the evidence projection.

## Deployment Plan

No data migration, new permissions or infrastructure changes. Counting
the projection takes work proportional to the rendered evidence.

## Related Issues/PRs

Prerequisite for the search follow-up in [#3841](https://github.com/miniforge-ai/miniforge/pull/3841).
N5 §3.2.6 and N7 §3.2.

## Checklist

- [x] Reproduce the cursor reset through keyboard input.
- [ ] Pass both runtimes, hosted CI and both reviews.
