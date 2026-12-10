<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: observe macOS ACLs on the held inode

## Overview

Extend the existing native ACL probe with an explicit descriptor metadata mode.
Share the same deny-only ACL policy across pathname and descriptor observations.
Provide the shared post-query identity guard used by qualified-root issuance and resolution.

## Layer and dependencies

Read-only native infrastructure foundation on main, after #2596.
The concrete next consumer is descriptor-bound authority record I/O for #2530.
Qualification in #2555 consumes the post-query guard separately from descriptor metadata.
This does not implement that transaction or confer storage qualification.

## Motivation

Pathname permissions do not establish the permissions of an already-open record after replacement.
A held unsafe inode can otherwise appear safe by querying its safe replacement.

## Changes in detail

Use Darwin's public `fstatx_np` for descriptor metadata and retain `lstatx_np` for pathname metadata.
Both paths share ACL validation, enumeration bounds, deny-only policy, and cleanup.
The existing path consumer now passes an explicit selector.
Unknown selectors and malformed, out-of-range, or unopened descriptors refuse.
No owner/mode, durability, or authority claims follow from this ACL query alone.
The pathname guard accepts its result only when a fresh device/inode observation still matches.

## Testing plan

Hold real file and directory descriptors, replace their pathnames, and put the grant ACL on either inode.
Require the descriptor and pathname checks to return the appropriate opposite verdicts.
Also cover deny-only and absent ACLs, unknown selectors, and invalid descriptors.
Run both Java 21 products, source Babashka, and a fresh isolated package serially.
Prove failure detection by querying pathname metadata instead of the descriptor and by omitting the grant refusal.
Run the existing native packet, strict lint, inferred strata, and Poly check.
Pure post-query tests cover unchanged identity and replacement during the query.

The native packet passed 82 tests/360 assertions in each of the four runtime contexts.
The descriptor cases passed six tests/30 assertions in each context.
Replacing descriptor metadata with pathname metadata produced four intended failures per context.
Accepting grant ACLs produced three intended failures per context.
All deliberate failures had zero errors.
The post-query guard passed two tests/three assertions in each context, including a fresh isolated package.
Omitting its identity check produced one intended failure and zero errors per context.

## Deployment plan

Read-only native metadata only; no provider, cluster, or live workload actions.
Fixtures create and modify only their own disposable files and directories.

## Related issues/PRs

Supports #2530's held-root record I/O fix after qualification in #2555.

## Checklist

- [x] Shared native policy and real substitution fixtures; strict lint and strata clean.
- [x] Native four-runtime proof and deliberate fault controls.
- [x] Shared post-query guard four-runtime proof.
- [x] Owner standards/adversarial review.
- [ ] Bounded signed commit and all CI/review merge gates.
