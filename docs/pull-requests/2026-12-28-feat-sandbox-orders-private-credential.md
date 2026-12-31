<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Protect local orders credentials across restart

## Overview

Give each standalone orders environment a private application credential.
The class 1 driver interface returns a private allocation record.

## Motivation

Reopening a service must preserve its connection to the installed fixture.
A clone needs a fresh credential even if its data and definition match.

## Changes in Detail

Create a new owner-only file for the environment under the service lock.
Bind the proof to the tenant, target, operation, run, environment and first
generation. Force publication and verify the stored bytes before returning
the protected pin. Retain its device, inode and change time alongside
the SHA-256 verifier. Only the verifier goes to the fixture.

Recheck ownership, permissions, file identity, scope and the pinned verifier
before calling the trusted driver. Keep the proof and verifier out of plans,
public references, evidence and logs. The driver still checks live authority.

## Testing Plan

Run the Sandbox credential integration tests with a private temporary root.
Reopen each installation and try the sibling verifier. Check links, changed
permissions during confirmation, extra bytes and uncertain publication.
Reopen the saved pin after a byte-identical replacement and refuse delivery.

## Deployment Plan

Use a dedicated canonical 0700 POSIX root on a supported local file system.
Protect its ancestors, ACLs, temporary directory and verifier store. Use one
trusted service process and serialize creation, use and removal. Other code
running as the same OS user is inside this trust boundary.

Persist the entire private pin before dispatch. If publication or custody is
uncertain, withhold allocation or access. Keep the record for investigation.
For rollback stop dispatch, fence access and retain credentials for protected
recovery until cleanup is confirmed. No endpoint is enabled here.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders fixture](https://github.com/miniforge-ai/miniforge/issues/3166)

## Checklist

- [x] Refuse replacement and require a fresh credential for a clone.
- [x] Keep the application proof separate from caller authentication.
