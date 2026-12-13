<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): readable high-contrast badges, no stray tokens, a contrast test

## Overview

The dashboard stylesheet now meets 4.5:1 in the light, dark and
high-contrast themes. That holds for every text token on every surface. It
also holds for the text of every rule that sets its own fill, such as the
badge chips.
A new test checks that contract, that every `var(--…)` is defined, and that
status tints mix with a surface.
Seventeen rules and three tokens that nothing referenced are removed.

## Motivation

Measured on `main` (WCAG relative luminance):

| Theme | Pair | Ratio |
|---|---|---|
| High contrast | error `#ff1744` on `--bg-hover` | 2.96 |
| High contrast | info `#2979ff` on `--bg-hover` | 2.86 |
| High contrast | info on its chip over `--bg-secondary` | 3.47 |
| High contrast | error on its chip over `--bg-secondary` | 3.80 |
| Dark | info `#60a5fa` on its chip over `--bg-secondary` | 4.497 |

`.badge-success`, `-warning`, `-error`, `-info` and `.risk-badge` mixed their
tint with `transparent`. Their contrast then depended on whatever surface
sat below them.

Six tokens were used but never defined. A `var()` with no definition and no
fallback leaves the property unset. In Chromium, `.empty-state` had `0px`
padding and `.empty-hint` showed in primary, not muted, text.

There was no test of any of this; earlier checks were by hand.

## Changes in Detail

### `app.css` (commit 1)

- High contrast: error is `#ff8a80` and info is `#82b1ff`. The worst pair
  for each is now 4.98 and 5.24. The theme's risk-critical, kanban-ready and
  kanban-done overrides repeated the status colors. They are removed, so
  those tokens follow the status colors as in the other themes.
- Dark: info is `#6cb0fb`, worst pair 4.90.
- Text-bearing tints mix with `--bg-secondary`, as `.badge-running`
  already did. This covers `.badge-*`, `.risk-badge` and the control-plane
  status and priority badges. On a `--bg-secondary` card nothing changes; on
  other surfaces the chip keeps the same tone.
- Undefined tokens:

  | Was | Now |
  |---|---|
  | `--hover-bg` | `--bg-hover` |
  | `--primary-color` | `--color-brand-secondary` |
  | `--text-tertiary` (3 uses) | `--text-muted` |
  | `--space-xxl` | `--space-xl`; `.empty-state` gains 32px padding |
  | `--accent-color`, `--error-color` | only in dead rules, removed |

- Removed, with no reference in any view, script or class builder:
  - the train-card section (`.train-list` through `.train-stats .stat-value`).
    Its `.train-name` rule also set the fleet table's train name to 14px, so
    that size moves to `.fleet-table .train-name` and the cell is unchanged;
  - `.kanban-filter-bar`, `.pane-filter-section`, `.pane-filter-label`;
  - `.workflow-timeline`, `.pane-label`, `.filter-count`;
  - `.clear-filters-btn` and its hover.

  Class names built at runtime (`badge-*`, `wf-status-*`, `progress-*`,
  `event-*`, `filter-chip-*`) were traced to their builders and kept.
- Removed unused tokens: `--color-train-active`, `--color-pr-blocked`,
  `--shadow-sm`.

### The contrast test and its helpers (commits 2, 5, 6, 8, 9 and 10)

The test resolves each theme's tokens from the stylesheet on the classpath,
following `var()`, `light-dark()` and `color-mix()`. Blocks for `:root` and
for the theme's selector apply in source order, as they share a
specificity. It mixes colors as `color-mix(in srgb, …)` does, rounded to
8-bit channels. Chromium paints the rounded
color: the dark info chip computes to `color(srgb 0.163 0.230 0.309)` and
paints as (42, 59, 79). It checks:

- each text token on each of the four surfaces;
- for every rule that declares both `color` and a `background`, the text on
  that fill, read from the rule's own declarations. There are 44 such
  states per theme, among them the badges, `.btn-primary` and the
  control-plane badges. Commit 5 replaced a fixed 20% tint with these
  declarations, so a changed tint is now caught.
  Declarations merge per selector in source order, the last one winning, as
  in the cascade. Each state an override produces is checked. A later rule
  or media query that changes one half of a pair is checked with the other.
  A `:hover`, `:focus` or similar rule starts from its base rule, so hover
  text is checked on the hover fill. `.btn-primary:hover` was never
  checked before, as its fill is a `color-mix()` token; it reads 6.36:1;
- every `var(--…)` the stylesheet uses is declared;
- no status or risk tint mixes with `transparent`.

A color the harness cannot resolve, such as `white`, fails the test rather
than passing. Only `transparent`, `none` and `inherit` are skipped, since
they give a rule no fill or text color of its own.
The WCAG arithmetic sits in `contrast-math` and the stylesheet reading in
`css-rules`. Both are test-helper namespaces, so each file keeps to three
layers.

## Testing Plan

- Against `main`'s stylesheet the new test fails 6 of 8 assertions. Against
  this branch, all 8 pass.
- Changing `.badge-info`'s tint from 20% to 50% fails `.badge-info` in all
  three themes. So does changing its text color to `white`.
- Commits 8 and 9 catch five overrides that the test missed before:
  - a later `.badge-info` rule with white text;
  - the same rule inside `@media`;
  - a second `color` in the same rule;
  - a later `background-color` after a `background` in the same rule
    (commit 9);
  - a later rule that changes only the background.
- Commit 10 catches three more: white `.btn-primary:hover` text, a later
  `:root` block that changes a status color, and a final declaration with
  no `;`.
- All web-dashboard tests: 351 tests, 0 failures.
- `bb pre-commit` passes for each commit.
- Headless Chromium, one sample page per theme:
  - no console errors;
  - 384 rules parse, against 401 on `main`; the 17 removed rules account
    for the difference;
  - the computed chip colors match the harness's mix;
  - `.empty-state` padding is 32px;
  - the fleet table's train name computes to 14px at weight 500, on `main`
    and here. Without commit 3 it was 14.4px.

## Deployment Plan

None. The stylesheet ships with the next dashboard build.

## Related Issues/PRs

The script and keyboard follow-ups for the dashboard are a separate change.

## Checklist

- [x] Contrast contract met in all three themes
- [x] Test fails on `main`, passes here
- [x] Dead rules and tokens removed
- [x] PR doc
