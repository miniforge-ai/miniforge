<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): verify signed state and implementation commits before publication

## Overview

Require a verified GitHub App signature before publishing catalog checkpoints or a reviewed implementation.

## Motivation

Hosted discovery used ordinary Git commits. The improvement workflow explicitly disabled signing on both
checkouts. Giving the implementation job a long-lived signing credential would expose it to generated code.

## Changes in detail

Babashka tasks own worker key setup, signature verification, discovery checkpoints and publication.
The CLI invokes `bb catalog:sign` from trusted source and passes the reviewed checkout as data.

Use GitHub's `createCommitOnBranch` mutation on a temporary branch and remove it after verification.
Check each signature, parent and batch of file changes and the final tree before publishing to the target.
Split large state updates across signed commits. Keep the worker read-only and use a disposable SSH identity
for its local commits. The trusted job signs the reviewed tree separately. On retry, reuse an existing
implementation head only after verifying its signature, parent and tree. Require GitHub's own signature
and the bot account of the App that issued the job token for every new or reused commit.
GitHub [uses its web committer for this mutation](https://docs.github.com/en/graphql/reference/commits#createcommitonbranch).
The trusted job records the signed commit ID in the attempt ledger before pushing. A retry must match
that exact ID, even if another GitHub-signed commit has the same author, committer, parent and files.
If the branch push never completed, fetch and verify the recorded commit by ID. Stop if it is unavailable.

## Testing plan

Exercise staged files, deletions, modes, payload sizes, signature rejection and mismatched commit data.
Run `catalog-signing-test` in both Babashka and the JVM test suite.
Check workflow permissions, the worker handoff and the published head in the catalog suites.

## Deployment plan

Run discovery from `main` and verify the state signature and public receipt. Check eligibility before
starting a manual improvement. Keep recurring implementation disabled during the pilot.

## Related work

Follow-up to #2604 and #3100. Base branch is `main`.

## Checklist

- [x] Exercise the signing and publication contracts locally.
- [ ] Confirm CI and review on the current commit.
