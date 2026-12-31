<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase) Check individual instructions in formatted guidance

Base branch is `main`. This first PR has no prerequisites.

## Overview

Check each enrolled obligation against a reviewed digest before accepting a formatted guidance block.

## Motivation

A selected rule can lose an instruction when its text is condensed.
Checking the rule ID alone misses changes such as a lost exception or a different threshold.

## Changes in Detail

Treat each required directive as one numbered line with a stable ID.
Reserve space for those lines ahead of optional behaviors. Count the complete formatted string.
An incomplete or ambiguous rendering produces a refusal with the missing IDs.
A digest identifies the exact rendered block, so a retry can distinguish another rendering.
The selector checks each enabled source against reviewed versions and matches the declared paths.
Uncertain scope reserves all enrolled instructions. Disabled packs contribute none.
The checker requires the numbered lines in order and rejects continuations and indented duplicates.
Catalog entries must fit on one line. Paths ending in parent directory segments count as uncertain.
Rule 210 reaches Clojure tests independently of rule 212. Its phase and path exclusions still apply.

## Testing Plan

Exercise the production formatter at exact fit and one unit below.
Delete a clause, duplicate it, change a threshold and remove a qualifier. Each must fail.

## Deployment Plan

The next PR supplies the reviewed catalog and connects this check to implementer dispatch.
Revert that consumer first. This PR leaves the prompt and enforcement gates unchanged.

## Related Issues/PRs

miniforge-ai/miniforge-standards#166, miniforge-ai/miniforge-standards#167 and #3606.

## Checklist

- [x] Coverage expectations are independent of generated text.
- [x] Existing enforcement is unchanged.
