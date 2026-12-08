<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(web-dashboard): Miniforge brand theme for the web console

## Overview

The web console served by `miniforge web` wore Thesium's theme family.
It had nine themes (Aurora, Warm, Cool and Royal, light and dark, plus
high contrast), with Bebas Neue and Roboto Condensed from Google Fonts. This PR replaces them with
the Miniforge brand from the miniforge.ai website tokens and four themes:
Auto, Light, Dark and High contrast. It also removes the stylesheet's
decoration: uppercase labels, letter-spacing, the idle pulse, glows,
gradients and hardcoded Material colors.

Status the console shows without measuring it (the sample event ticker,
trend arrows, a connection label that never updates) is the follow-up PR,
`2026-12-08-claude-miniforge-ux-review-6rhttj-dashboard-truth.md`.

## Motivation

- `design/ux-miniforge.md` "Miniforge Web Console"
  (miniforge-ai/miniforge-standards#152) requires the miniforge.ai
  tokens and no other product's themes, palettes or fonts.
- `foundations/ui-restraint` (dewey 060): UI-013 forbids uppercase
  eyebrow labels. UI-020 asks for one documented accent with status
  colors kept separate. UI-021 forbids decorative gradients and glows.
  UI-023 asks for the product's font stack, and UI-025 forbids idle
  looping animation.

## Changes in Detail

1. **Tokens** (`app.css`). One `:root` block declares each token as a
   `light-dark()` pair. `color-scheme: light dark` makes Auto follow the OS.
   `[data-theme="light"]` and `[data-theme="dark"]` only pin
   `color-scheme`. Token names are unchanged, so the rest of the stylesheet
   keeps working.
   - Neutrals: page `#edebe8` / `#131518`, raised `#ffffff` / `#1c2024`,
     inset `#f2f1ef` / `#24292e`, hover `#e7e5e1` / `#2a3036`, border
     `#d8d6d3` / `#2e343b`.
   - Text `#1b1d20` / `#dad9d9`, secondary `#5d646d` / `#9aa2ab`, and muted
     `#5f656c` / `#8f97a0`. Muted reaches 4.5:1 on every neutral surface,
     hover included, so the stale and unknown badges pass.
   - Forge `#ff5e1a` (`--color-brand-primary`) fills primary actions only.
     Text on it is `--text-on-brand` `#1b1d20` (5.5:1).
   - `--color-brand-secondary` `#b3410b` / `#ff8a50` colors accent text,
     links, selection and hover marks, and focus rings (`--border-active`).
     It reaches 4.5:1 or more on every neutral surface. The website's ember
     `#d94e0f` is 3.5:1 on the light page, so it is not used.
   - Status: success `#246128` / `#4ade80`, warning `#784a05` / `#facc15`,
     error `#a12020` / `#fa9595`, info `#175792` / `#60a5fa`, running
     `#0e6a83` / `#22d3ee`. Badges draw status text on a 15 to 20% tint of
     the same color, and that pair reaches 4.5:1 over every neutral
     surface. This sets the light values and the dark error. Risk, PR, train
     and kanban tokens alias the status set. Blocked is warning, ready is
     info, done is success, critical is error, and running is cyan.
   - Shadows are faint in light mode and transparent in dark mode, where
     surfaces layer.
   - High contrast keeps its black and white surfaces. Its brand is forge,
     warning moves from orange to yellow `#ffd600`, running moves to cyan
     `#00e5ff`, and the white glow shadows are gone.
   - Fonts: `"IBM Plex Sans", system-ui, …` and `"IBM Plex Mono",
     ui-monospace, …`, with no `@import` or CDN. `--font-display` is the UI
     font. Body letter-spacing is `normal`.
   - `--radius-sm` and `--radius-md` were used but never defined. They are
     now 4px and 6px.
2. **Theme picker** (`views.clj`, `app.js`, `en-US.edn`). `theme-options`
   lists auto, light, dark and high-contrast with catalog labels. In
   `app.js`, Auto is the default and the state when nothing is stored:
   choosing it removes the stored key. Any other stored value, such as
   `aurora_dark`, normalizes to Auto and is rewritten on load. Storage
   access is wrapped in try/catch.
3. **Decoration removed.** All 16 `text-transform: uppercase` rules and
   their 15 positive `letter-spacing` values are gone. So are the `pulse`
   keyframes on the reconnecting dot and the glows on the connected and
   running dots. The blur behind the modal scrim and the remaining Roboto
   font references are gone too.
   `prefers-reduced-motion` now ends transitions at once.
4. **Filter styling.** Removed a late override block that repainted chips,
   the scope badge and the global filter bar in Material greens and blues,
   with a gradient. Also removed the unused `.filter-section-global/-local`
   gradients, the emoji prefixes on chip labels, and the unused `.scope-icon`
   and `chip-fade-out` animation. Control-plane badge tints now use status
   tokens instead of a hardcoded orange. `app.css` has no gradient left.
5. **Accent use.** Links, hover borders, the active nav item, the open
   workflow card's side mark and the global filter chips' border use the
   accent text color. Global chip labels and the count in an active filter
   option use primary text, because secondary text is under 4.5:1 on that
   tinted fill. A single `:focus-visible` ring (2px, offset 2px over the
   surface) covers every focusable element. Workflow card summaries draw it
   inset, because the collapsed card clips its overflow. The control-plane
   input no longer removes its outline. A filter chip's remove button uses
   the chip's own text color at full opacity, so it reaches 4.5:1 on the
   tinted global chip too. Task Status column counts use primary text on
   their status-tinted headers. A column heading, which adds a status
   filter, shows an underline on hover; accent text was under 4.5:1 on
   the tint. Archived workflow cards, stale workflow summaries, and
   unreachable, completed or terminated agent cards no longer fade with
   opacity, which pulled their text under 4.5:1. Their section heading,
   status badge and side mark still show the state. Buttons use the UI font, and the primary button's hover color
   is the `--color-brand-primary-hover` token. Toasts are a raised token
   surface with a status side mark instead of Material fills with white
   text.

### Not in this PR

Six tokens the stylesheet reads were never defined on `main`:
`--accent-color`, `--error-color`, `--hover-bg`, `--primary-color`,
`--space-xxl` and `--text-tertiary`. The `.filter-count`,
`.clear-filters-btn` and `.pane-label` rules hold hex and `rgba()`
literals, and no view or script uses those classes. A follow-up maps the
tokens and deletes the dead rules.

High contrast keeps `main`'s info `#2979ff` and error `#ff1744`. On their
own 20% tint, info badges measure 3.47:1 and error badges 3.79:1. The same
follow-up raises them.

## Testing Plan

1. New `views-test/layout-offers-the-four-miniforge-themes` pins the option
   values, their order, the catalog labels, and the absence of retired
   palette ids.
2. All web-dashboard test namespaces pass on the `:dev:test` classpath.
3. Chromium checks under Playwright:
   - Each token resolves under every `data-theme` value with the OS in light
     and in dark.
   - A stored `aurora_dark` renders as Auto.
   - `color-mix()` resolves over `light-dark()` values.
4. Screenshots at 1440×900 of six pages in Light, Dark and High contrast,
   and of Auto with the OS in dark mode.
5. `bb pre-commit` passed before every commit.

## Deployment Plan

None. These are static assets and SSR markup. A browser that stored a
retired theme id shows Auto on its next load.

`light-dark()` needs Chrome 123, Firefox 120 or Safari 17.5, or later.
Older browsers render without theme colors.

## Related Issues/PRs

1. Standards: `foundations/ui-restraint.mdc` (dewey 060) and
   `design/ux-miniforge.md` "Miniforge Web Console", added in
   miniforge-ai/miniforge-standards#152 and pinned here by #2688.
2. Follow-up: `2026-12-08-claude-miniforge-ux-review-6rhttj-dashboard-truth.md`.

## Checklist

- [x] No Thesium theme id, palette or font remains in the component
- [x] Auto is the default and follows `prefers-color-scheme`
- [x] A stored legacy theme falls back to Auto
- [x] Forge fills primary actions only; accent text and focus rings reach
      4.5:1
- [x] Status colors are separate from the brand
- [x] No uppercase transform, idle animation, glow or gradient remains
