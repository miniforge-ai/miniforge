<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Authenticate a separate session per local credential

## Overview

Issue a private operator key and a signed record for one explicitly
approved local installation. Authenticate each request before passing
the session ID and command to an enrolled route.

## Motivation

Two sessions for the same human can have different leases. A shared
principal alone cannot identify the holder.

## Changes in Detail

Create the key once. Sign the session UUID, approved settings, file
identity, verifier and validity interval. Check those facts again
under the authority lock on each signed request and require the
registry to confirm the exact active record. Reuse the local caller
signature and the existing private file checks. Nothing in the HTTP
request can select an acting session.

The file registry signs the session record together with its registration
ID, store identity and revision. Confirm each record against the pinned
store. A second revision permanently withdraws the session. A lost reply
can be reconciled with the original registration ID.

## Testing Plan

Use two private roots with matching operator settings. Cross their
credentials and signed records, withdraw a session, alter the expiry,
release the lock and replace the original key. Count route calls and
verify their session IDs. Reopen file signing custody and the registry with
fresh handles. Confirm access, withdraw the session, then reopen again
and reject both access and reactivation. Exercise the existing local socket command.

## Deployment Plan

Use a private root and a fresh registration UUID per session. Pass the
approved registry directory and its pinned identity separately. Protect ancestors and ACLs. Supply the
approved settings independently of local.edn. Serialize enrollment,
key changes and withdrawal with the same service lock. Protect the
active registry, trusted time and signing custody across restart.
Do not activate a key without the corresponding confirmed record.
Recheck target, scope and requested action in each route. On rollback,
withdraw active sessions and drain listeners before retiring their
keys. Retain protected recovery records and outstanding lease state.

## Related Issues/PRs

- [Operation authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Confirm the installation and private key under the service lock.
- [x] Refuse cross-session requests despite matching operator identity.
- [x] Keep the wire format and principal-only handler unchanged.
