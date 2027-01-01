<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-opsv): publish the registered N6 artifact types

## Overview

API surface class 1. Use the N6 §3.1.1 types for new experiment packs,
policy proposals, verdicts and metric snapshots in the OPSV workflow.

## Motivation

The shared schema already accepts all four types, but a consumer selecting
by type would miss records written as manifests, reviews or telemetry.
Changing only the writer would also prevent a run started before the
upgrade from finalizing its evidence.

## Changes in Detail

Keep the ordered material descriptors in one catalog. Synthesis and
verification use the same policy descriptor. Ramp observations and
verification measurements use the metric snapshot type. Convergence
and actuation reviews keep their existing tags.

During finalization, admit the prior generic type only for the same
material kind. For the earliest records, whose identity did not include
the type, require the original tag for each migrated kind. A relabeled
legacy verdict must not pass as a new verification report.
Preserve the protected record, workflow, bundle, identity,
reference and content checks. No new schema types, permissions or effects.

## Testing Plan

Reopen the nine published records from the simulated lifecycle. Check
each material kind, type and count, including both policy versions.
Finalize legacy and mixed runs. Reject a well-formed record whose type
belongs to a different material. Publish identical snapshots under both
types and read back both IDs. Check recovery plan admission through the
same artifact reader.

## Deployment Plan

The type participates in identity. New writes can have different IDs;
old files and references are not rewritten. Upgrade readers and writers
together before resuming. A prior binary cannot finalize a run containing
newly typed records. Consumers filtering generic types must also select
the registered N6 tags. This change does not add policy diffs.

## Related Issues/PRs

Follows [schema admission](2026-11-03-feat-opsv-artifact-type-support.md)
and implements the artifact types for N7 §7.1.

## Checklist

- [x] Reproduce generic publication through the real artifact store.
- [x] Check compatibility and wrong-type rejection in Babashka.
- [ ] Complete JVM validation, CI and both reviews.
