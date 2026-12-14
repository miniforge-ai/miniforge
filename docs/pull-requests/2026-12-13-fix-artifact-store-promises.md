<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(artifact): both artifact stores keep one set of promises

## Overview

This PR writes down what an `ArtifactStore` promises and fixes the two
bundled stores to keep it. API surface class 1: in-process protocols and EDN
values.

## Motivation

The mutable artifact store is part of need 3 of the
[hosting-target contract](../architecture/hosting-target-contract.md)
(#2734). Its protocol gave one line to each operation, and the two stores
differed. Whoever writes an object-store adapter could not know which of them
to copy.

The Datalevin store, which only development code opens:

1. threw on an artifact with a nil field;
2. kept, after a second save, the fields that the new artifact no longer had;
3. returned false for a link to a missing artifact, but still changed the
   other one;
4. linked an artifact to itself;
5. returned links as a set and a filtered query as a lazy sequence, where the
   schema and the protocol say vector; and
6. returned nil from `close`, so a caller could not tell whether every change
   was stored.

The Transit store, which miniforge uses, returned a lazy sequence for an
empty query.

## Layer

Adapter, in the `artifact` component.

## Changes in Detail

1. `interface/protocols/artifact_store.clj`: the promises.
   1. A save replaces the artifact but never its links, which only grow.
   2. A link to a missing artifact, or to itself, changes nothing.
   3. `close` returns true only when a store opened next has every change.
2. `datalevin_store.clj`: an artifact without its links is stored as one
   value, so a save replaces it whole. A link is one transaction, so a missing
   artifact refuses both sides.
3. `protocols/records/transit_store.clj`: a query always returns a vector.

### Decisions

1. The new Datalevin layout does not read the old one. Development code opens
   a new directory each time, so no data is kept in it.
2. The protocol does not promise to tell an artifact it cannot reach from one
   that does not exist. Both load as nil.

## Testing Plan

`store_promises_test.clj` in the `miniforge` project runs three tests over a
real directory, each with both stores:

1. a save replaces everything but the links;
2. a refused link changes nothing; and
3. a store opened next has every change, and answers queries with a vector.

## Deployment Plan

Merge to main. The Transit store's only change is the type an empty query
returns.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract.

## Follow-ups

A conformance fixture that checks any adapter against these promises.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
