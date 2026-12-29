<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(opsv): reserve permanent apply without enabling authority

## Overview

Reserve the N10 permanent-apply effect class on the internal EDN
transaction contract. This foundation does not issue or execute apply
or rollback authority.

## Motivation

The transaction schema accepts the grant class vocabulary. The legacy
commit path can admit an unenforced marker for other effects, so adding
the class to the vocabulary alone would leave an unintended route.

## Changes in detail

Classify permanent apply by its class or reserved proposal binding.
Refuse it in direct grant issuance, delegation, generic authorization, and legacy
commit. Adopted issuance remains closed until exact bindings and gate
checks are implemented. Temporary experimentation keeps its own profile.

## Testing plan

Prove record admission does not permit legacy, unenforced, or generic
authority. Exercise the adjacent staging experiment and ordinary deploy
contracts on Babashka and Java 21.

## Deployment plan

Base: `main`. This changes no provider behavior or runtime defaults.
The exact typed scope and adopted issuance are a separate slice; runtime
dispatch, postconditions, and rollback must come after that slice.

## Related issues and PRs

- [#2728: permanent apply authority contract](https://github.com/miniforge-ai/miniforge/pull/2728)

## Checklist

- [x] Verify fail-closed authority and existing effects on both runtimes.
- [ ] Pass CI, both reviews, and the final merge gates.
