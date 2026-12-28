<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: split the PR lifecycle controller's state and PR text out

## Overview

`controller.clj` had seven layers, over the limit of three (rule 210, SL003). Its state
functions and the text of the PR it opens move to two new namespaces, and it is down to
three layers. Nothing it does changes.

## Motivation

The lint hook refuses any commit that touches a file over the limit. The next change to
this file is the push that opens a PR, which is part of #2944.

## Changes in Detail

1. `controller_state.clj` is new. It holds `update-status!`, `add-history!`,
   `fail-controller!`, `iter-budget-result`, `config-map`, `fix-completion-data` and
   `failed-status`.
2. `pr_text.clj` is new. It holds the commit message, the PR title and the PR body.
3. Three private helpers with one caller each are now part of that caller:
   `invalid-transition-anomaly`, `result-status` and `remove-nil-values`.
4. `controller.clj` refers to `update-status!` and `add-history!` by name. Its 30 or so
   calls to them stay as they were, so the diff shows only what moved.
5. The component's interface is unchanged.

## Testing Plan

1. The controller's tests pass, with the moved functions called where they are now.
2. Each function body was compared with the old one, layer labels and prefixes aside.
   The only differences are added docstrings, new names, and the helpers in item 3
   above.

## Deployment Plan

Merge to main. No configuration changes.

## Related Issues/PRs

1. #2944: the next change to this file.

## Checklist

- [x] Updated the tests that name a moved function.
- [x] Added docstrings.
