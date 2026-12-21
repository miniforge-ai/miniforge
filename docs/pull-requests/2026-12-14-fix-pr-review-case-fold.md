<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr review folds a changed path as macOS does before comparing it with the rules

## Layer

1. `bases/cli`: `pr-review.rule-source/touches?` and a new `fold`, with their tests.

## Overview

`mf pr review` refuses a PR that changes the rules it is reviewed against (#2958, #2978). It compares each path the PR
changes with the rule path, ignoring case, because on a case-insensitive filesystem such as macOS's default a PR's
`Standards/x.mdc` is a file under `standards`. It ignored case with `toLowerCase` alone. macOS folds more than that: on
this Mac's APFS volume, `ſtandards/rule.mdc` (with U+017F, a long s) opens `standards/rule.mdc`, but
`(.toLowerCase "ſtandards")` is still `ſtandards`. A PR authored on Linux that adds `ſtandards/miniforge/x.mdc` lists
only that path as changed, so the gate let it through, and a review on macOS then read the PR's file as a rule.

## Motivation

A push security review flagged the comparison. The check on this Mac confirmed that APFS opens the long-s spelling as
the ASCII directory. #2978's Known Limit 2 said a rule path in ASCII could not be reached under another spelling; this
shows it can.

## Changes in Detail

1. New `fold`: lower case, then upper case, then lower case again, all with `Locale/ROOT`, then NFC. The upper and lower
   pass folds what APFS folds and `toLowerCase` does not: `ſ` to `s`, `ß` to `ss`, the ligature `ﬁ` to `fi`. Lower case
   comes first so that `fold` depends only on a path's lower case: `STRAẞE` (a capital sharp s, which upper case leaves
   as it is) and `straße` both fold to `strasse`. NFC makes a decomposed `é` equal the composed one, as macOS compares
   names.
2. `touches?` compares `fold`ed paths in place of lowercased ones. Where `fold` folds more than APFS, it only refuses
   more: a dotless `ı` folds to `i`, which APFS keeps apart.

## Behavior Changes

1. A PR that changes a path folding to a rule path under these rules is refused. Every path refused before is still
   refused: `fold` is a function of a path's `toLowerCase`, so two paths equal in lower case fold alike.

## Known Limits

1. `fold` follows Java's case mappings, not APFS's own table. A letter APFS folds to another but Java's upper-then-lower
   does not would still pass. The letters checked on APFS (below) all fold alike or, for `ı`, fold more.
2. The real-repository case added here cannot tell the old fold from the new on macOS: the fixture writes `ruleſ/a.mdc`
   through APFS, which changes `rules/a.mdc`, and git lists both. On Linux, as in CI, it lists only `ruleſ/a.mdc`. The
   unit test catches the old fold on both.
3. A rule path outside the reviewed worktree (`--standards` or `--pack` pointing at another checkout) is compared with
   nothing the PR changes. Only the operator chooses those paths; the same review flagged it, and #2978's change check
   is scoped to the reviewed worktree by design.

## Testing Plan

1. `rule-source-test` under babashka: 16 tests, 86 assertions, 0 failures. New cases: a long s in a directory, a
   Kelvin sign (U+212A) in a file name, a decomposed `é`, a sharp s, a capital sharp s (U+1E9E) against `straße`, and
   the ligature `ﬁ`, each touching its rule path; and a PR on a real repository that adds `ruleſ/a.mdc` under
   `--standards rules`, refused.
2. Mutants of `fold`, each failing `a-changed-path-touches-the-rule-path-test`: lower case only (the old code), no
   first lower case (upper then lower, which fails the capital sharp s), and no NFC.
3. On this Mac's APFS volume, a file under each of these opens the same file: `standards` and `ſtandards`, `strasse`
   and `straße` and `STRAẞE`, `fix` and `ﬁx`. `fix` and `fıx` (dotless) are different directories.
4. clj-kondo reports nothing on the changed files.

## Deployment Plan

No configuration. The refusal message is unchanged.

## Related Issues/PRs

1. #2978, whose case comparison this extends, and #2958 before it.

## Checklist

- [x] A long-s spelling of a rule directory is refused
- [x] Paths refused before are still refused
