<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: the hosting-target suite checks the ledger, publication and audit sink

## Overview

`bb qualify hosting-target/conformance` now runs the ledger store and publication
storage fixtures. Miniforge's local target names an adapter for each, and one for the
audit sink. Part of #2734.

## Motivation

The suite ran the fixtures of two needs: key custody and the audit sink. The local target
named an adapter for the first only. The fixtures and local adapters for the ledger,
publication storage and the audit sink are on main, but the command did not use them.

## Layer

Application: the `hosting-target` component, which only the `qualification` project
contains. No shipped product changes.

## Changes in Detail

1. `needs.clj`: the ledger store and publication storage get their fixtures, with the
   checks each reports.
2. `local.clj`: three local adapters, each in a new folder for every check.
   1. `ledger-store`: the journal ledger.
   2. `artifact-publication`: the publication directory.
   3. `audit-sink`: entries in a directory, with their checkpoint in a journal ledger.
3. `local_sink.clj` is new. It opens the local audit sink and tampers with its files, as
   that need's checks ask. To rewrite an entry, it has another sink write the new one and
   copies that file over.
4. `audit-sink` interface: `directory-entry-file` names the file that holds an entry.
5. `local.edn` names the three adapters.
6. The `qualification` project contains `artifact` and the components that needs.
7. `hosting-target-contract.md` says which fixtures the suite runs.

## Testing Plan

1. `local_target_integration_test.clj` runs the shipped target file. Of its 27 criteria,
   20 pass and 7 are unrun.
   1. Four of the seven need another identity, which nothing on one machine supplies.
   2. The other three are the needs the suite has no fixture for: the cluster, the image
      registry and the artifact store.
2. The component test checks that each need lists what its fixture reports.
3. Four changes to the adapters each made the project test fail: a store that is never cut
   off, a memory ledger in place of the journal, and tampering that does nothing, for a
   rewrite and for a deletion.

## Deployment Plan

Merge to main. Nothing runs the command by itself.

## Known Limits

The local target still cannot pass. Its verdict stays incomplete until every need has
joined and a target supplies another identity.

## Related Issues/PRs

1. #2734: the contract, its ports and this suite.
2. #3217: the suite command.
3. #2799, #3027, #3028, #3209: the adapters and fixtures that join it here.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
