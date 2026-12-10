<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Durable catalog identity and review memory

## Scope

Pure registry functions preserve stable mechanism keys and identity aliases.
They retain product assessments with snapshot provenance.
Adoption and table choices stay attached to their mechanism across source revisions.

## Dependencies

Base branch: `feat/oss-catalog-assessment`. Depends on #2573 and #2572.
The publication layer consumes these functions.

## Format contract

Previous catalog state is the versioned output from `merge_catalog`.
Unversioned source captures are incoming data. Publication rejects them as
persisted state before making source or model requests.
Assessment producers record source commits; retained judgments preserve those revisions.

## Validation

Exercise identity changes, cross-repository mismatch rejection, duplicate identity
protection, durable choices, and retained product judgments outside the active queue.
