<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: decide which registry requests a run's credential admits

## Overview

A new component, `registry-admission`, issues registry credentials for one run each and
decides what becomes of each request made with one. It uses no network. Part of #2734:
the first half of the registry's local adapter (need 2 of the hosting-target contract).

## Motivation

The registry port (`registry-scope`) has an in-memory fake and no adapter. A registry run
on one machine or in a local cluster knows nothing about runs. Something in front of it
has to check every push and pull. This PR is that check. The next PR adds the HTTP server
that applies it and implements the port.

## Layer

Domain: no I/O but an atom the caller passes in. Only the `agent-environments` project
contains the component. No shipped product does.

## Changes in Detail

1. `credentials.clj`: issues a credential, revokes it, and finds whose credential a
   request carries. It keeps a SHA-256 digest of each secret and compares digests in
   constant time. Secrets are 256 random bits.
2. `forms.clj`, `query.clj`, `request.clj`: read a request's method, path and query.
   1. They know only the requests that a push or a pull makes. Deleting, and listing every
      repository, are not among them.
   2. The target to forward is written again from what was read. The registry never sees
      text that was not checked.
3. `core.clj`: the decision. A request is forwarded, answered (the version check), or
   refused with a status and an error body that registry clients read.

### Decisions

1. **Each request is checked, and no token is handed out.** The contract planned a token
   service. A registry accepts such a token until it expires, so a revoked run could go on
   pushing. Here the next request after a revocation is refused.
2. **The credential is judged first.** A client without one gets 401 for any path, so it
   learns nothing about which repositories exist.
3. **A mount touches its source repository too.** `from` must be a repository's name under
   the run's own prefix. Otherwise a run could take a blob from another tenant.
4. **A mount without a source becomes a plain upload.** The specification lets a registry
   look for the blob in every repository then.
5. **A query parameter given twice is refused.** The registry might take the other value.
6. **A list with a parameter not known here is refused.** Tags and referrers come in pages,
   by `n` and `last`. A registry may name its cursor something else. Dropping that would
   give the client the first page again, without end.

## Testing Plan

1. 11 tests, 59 assertions, no network. They cover each form a push or a pull makes, the
   requests that are refused, mounts, expiry, revocation, altered secrets and malformed
   headers.
2. 33 mutations of the component, all caught. Six went uncaught until tests were added
   for another run of the same tenant, a mount from another run, a password with text after
   it, and the two length limits.

## Deployment Plan

Merge to main. Nothing uses the component until the gateway does.

## Known Limits

1. Credentials are held in memory. A restart ends them all, and runs need new ones.
2. Cancelling an upload (`DELETE` on an upload session) is refused. The registry's own
   cleanup removes uploads that were never finished.

## Related Issues/PRs

1. #2734: the hosting-target contract and its adapters.
2. #2961: the conformance checks for the registry port, which the gateway has to pass.

## Checklist

- [x] Added tests.
- [x] Added the component to the workspace and its project.
