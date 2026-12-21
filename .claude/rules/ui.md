---
paths:
  - "**/*.css"
  - "**/*.scss"
  - "**/*.html"
  - "**/*.js"
  - "**/*.mjs"
  - "**/*.cljs"
  - "**/*.cljc"
  - "**/views/**/*.clj"
  - "**/views.clj"
  - "components/tui-views/**/*.clj"
  - "components/tui-engine/**"
  - "components/web-dashboard/**/*.clj"
  - "bases/cli/**/tui/**/*.clj"
  - "bases/cli/**/tui.clj"
  - "bases/cli/**/web/**/*.clj"
  - "**/messages/*.edn"
---

# UI changes

This file is loaded when you touch a view, style, script or message
catalog. Before you change one, read
`standards/miniforge/foundations/ui-restraint.mdc` (dewey 060) and, for the
web console, the "Miniforge Web Console" section of
`standards/miniforge/design/ux-miniforge.md`. The checklist below
summarizes them; those files are the rule.

- Status, counts, trends and freshness come from measured data. A live
  view never shows hardcoded or sample status. A sample is labeled as one
  and feeds no computed value.
- A trend names its comparison window. With no earlier data, show no
  trend.
- Locked features stay visible with their real structure and dimmed
  outputs. Only the unlock action and a labeled-sample control are live.
- No slogans, emoji labels or internal component names. A command or path
  the operator must run or open is allowed.
- Sentence case; no uppercase or letter-spaced eyebrow labels. The TUI is
  exempt.
- Brand is miniforge's own, never Thesium's themes, palettes or fonts.
  Forge `#ff5e1a` is for primary-action fills only; link text, focus
  rings and selection marks are `#b3410b` / `#ff8a50`; text on a forge
  fill is `#1b1d20`. Status colors never reuse the accent.
- No decorative gradients, glows, blur or shadows. Lists and tables render
  as lists and tables, not card grids.
- Color never carries meaning alone. Motion only for changes the user
  caused or must notice, and for progress indicators while work is
  pending.
- The PR says what each new UI element lets the user understand or do.
