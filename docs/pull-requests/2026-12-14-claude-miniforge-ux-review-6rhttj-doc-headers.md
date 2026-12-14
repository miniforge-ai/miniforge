<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(pull-requests): add the license header to three PR docs

## Overview

`project/header-copyright.mdc` (dewey 810) covers `docs/**/*.md`. Three PR
docs on main open with their title and no header comment. Each gets the
rule's remediation template, unchanged, above its title.

- `2026-11-01-fix-llm-rate-limit-message-catalog.md`
- `2026-12-08-fix-platform-4119-private-kubernetes-tls.md`
- `2026-12-08-fix-platform-4119-runtime-tolerations.md`

## Testing Plan

A check of every tracked `docs/**/*.md` for `Copyright` in its first five
lines lists no file after this change. `markdownlint` passes on all four
files.

## Checklist

- [x] Header matches the rule's remediation template
- [x] No other text changed
