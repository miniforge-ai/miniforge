<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a registry client for the hosting-target suite

## Overview

The hosting-target suite gets the client that pushes an image to a registry and pulls it
back. The registry gateway's tests use it now. Part of #2734.

## Motivation

The suite has to say whether a credential is allowed or refused. The gateway tests' client
could take access in part for a refusal. When the registry refused the manifest, that client
did not ask for the blob, and when it refused the blob, it dropped the manifest it had read.

This is the lower part of #3478, which adds the adapter that uses the client. A review of
the client there found the faults below.

## Layer

Application: the `hosting-target` component, which only qualification runs use. No shipped
product changes.

## Changes in Detail

1. `registry_http.clj` and `registry_image.clj` move here from the gateway's tests. The
   fixtures there are deleted.
2. **An attempt is allowed or refused as a whole.** A pull asks for the manifest and the
   blob, and a push sends both, whatever the first gives. When the two differ, the attempt
   counts neither as allowed nor as refused, and every check it is part of fails.
3. **One status counts as done:** 200 for a read, 201 for a blob or a manifest, and 202 for
   an upload that began. An upload goes on only from a 202 that names a place.
4. A pull compares the manifest and the blob with what was pushed. Other bytes count
   neither as allowed nor as refused.
5. A request ends after 60 seconds, its answer's body included, or once that body is longer
   than 8 MiB. Both limits are in `registry.edn`. `registry_limits.clj`, new, checks them
   against a schema when it loads, and its error names a bad key.
   The error for a long answer is in `messages/system.edn`, new.
6. The client sends a registry's login to that registry's origin only. An upload that a
   registry sends elsewhere goes without it.
7. A request without a credential sends no `Authorization` header. It sent an empty login.
   A pull names the manifest's type in `Accept`. Without it, `registry:3` answers 404 for an
   OCI manifest it holds.
8. `manifest.json` is the image: a valid OCI manifest whose config and layer are one
   two-byte blob. The tests' image had `{}` for a manifest, which a registry that reads
   manifests refuses.

### Known Limits

1. The client follows no redirect. A registry that sends a blob's reader elsewhere, as one
   over an object store can, fails the checks. It cannot pass them wrongly by that.

## Testing Plan

1. `registry_image_test.clj` has servers that refuse, begin or finish only a part of a push
   or a pull, that answer with other bytes, that never answer, that stop in the middle, and
   that send more than the client takes.
2. `registry_http_test.clj`: an upload ends at the address the registry gave, whether that
   has a query or not. The login goes to the same scheme, host and port only.
3. `registry_limits_test.clj`: a limit that is missing, or no positive whole number, is
   refused by name.
4. The gateway's own tests pass with the moved client. Their stand-in registry now answers
   404 for a manifest whose type the client does not accept, as `registry:3` does.
5. Eleven weakened versions of the client each failed a test.

## Deployment Plan

Merge to main. Nothing but tests calls the client until #3478.

## Related Issues/PRs

1. #2734: the hosting-target contract and its delivery list.
2. #3478: the adapter that uses the client.
3. #3258, #3408: the registry gateway.

## Checklist

- [x] Added or updated tests.
