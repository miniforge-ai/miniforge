<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Sign local client requests through enrollment

## Overview

Construct a local Sandbox request from the trusted operator enrollment and a typed command.

## Motivation

The CLI should be able to prepare a signed request without reading the credential into its own settings.
An invalid command should fail before the client asks the signer to use the protected key.

## Changes in Detail

API surface class 2 uses the existing first-party routes and mutation validation. Copy a bounded body once
for validation, signing and delivery. Derive the principal and caller from the enrollment and ask the
local operator signer for the signature. Retain the existing request function for callers that manage a key.

## Testing Plan

Compare signed headers and body bytes for reads and mutations before and after credential replacement.
Exercise missing keys, stale times, malformed commands and invalid enrollment. Check client and local
handler integration, project isolation, Polylith, lint and the stable test plan.

## Deployment Plan

The trusted host owns the credential path, enrollment and protected directory. Coordinate rotation
between requests. Keep signed headers private, pin the destination, disable redirects and reauthorize
every delivery. Never retry a mutation automatically. Roll back by disabling the calling adapter.
No listener, credentials or installation are created by this change.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Operator signing](https://github.com/miniforge-ai/miniforge/pull/3531)
- [Client requests](https://github.com/miniforge-ai/miniforge/pull/3508)

## Checklist

- [x] Keep unsigned inputs out of transport.
- [x] Keep enrollment separate from authorization.
