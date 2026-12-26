<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: miniforge's registry gateway as a hosting-target adapter

## Overview

A target file can name `ai.miniforge.hosting-target.local-registry/image-registry`, and the
suite then checks miniforge's registry gateway in front of a registry the file gives. Part
of #2734.

## Motivation

The gateway passed the registry checks in its own tests, in front of a stand-in. Nothing let
an owner run those checks on the gateway and a registry of their own.

## Layer

Application: the `hosting-target` component, which only qualification runs use. No shipped
product changes.

## Changes in Detail

1. `local_registry.clj` is new. Each check gets two new gateways on this machine, and the
   ones before stop. The second is the other host that a credential must not work at.
2. `registry_http.clj` and `registry_image.clj` move here from the gateway's tests, which
   use them from here. They are the client that pushes and pulls.
3. `manifest.json` is the image they push: a valid OCI manifest whose config and layer are
   one two-byte blob. The tests' image had `{}` for a manifest, which a registry that reads
   manifests refuses.
4. A request without a credential sends no `Authorization` header. It sent an empty login.
   A pull now names the manifest's type in `Accept`. Without it, `registry:3` answers 404
   for an OCI manifest it holds.
5. `local.clj` and `suite.clj`: adapters from the new namespace count as miniforge's own.
6. The client sends a registry's login to that registry's origin only. An upload that a
   registry sends elsewhere goes without it.
7. A pull compares the manifest and the blob with what was pushed. Other bytes count
   neither as allowed nor as refused.
8. A request ends after 60 seconds, its answer's body included. The gateways under test
   wait 30 seconds for the registry. `registry.edn` has both.
9. An adapter can return `:close!`, and the suite calls it after the need's checks. This
   adapter stops its last two gateways there.
10. `registry-gateway` has a new interface function, `host`: what clients call a gateway.
    The adapter asked each gateway's `probe` before, which needs the registry.
11. `hosting-target-contract.md` and `local.edn` say how a target names the adapter.

### Decisions

1. **The adapter has a namespace of its own.** The gateway needs the JDK's HTTP server.
   The rest of the component runs without it.
2. **The registry's login is in a file.** A target file says where a secret is, never the
   secret.
3. **An expiry is waited out for real**, about half a minute in a run of the suite. The
   test of the adapter leaves that hook out and tests the wait on its own.

## Testing Plan

1. `local_registry_test.clj` runs the checks over HTTP in front of the gateway tests'
   stand-in registry. Ten pass, and the eleventh is unrun without its hook. Another test
   connects to each gateway: none listens after the next check starts, or after `:close!`.
2. With a login the registry does not take, the checks that use a credential fail.
3. `local_target_integration_test.clj`: the adapter without a registry fails every check in
   the suite's report.
4. The gateway's own tests pass with the moved client, and after the adapter's in one
   process. The JDK reads its cap on connections once, when a process makes its first
   HTTP server. Both test files now start a gateway first (`stub/gateway-first`).
5. `registry_http_test.clj`: an upload ends at the address the registry gave, whether that
   has a query or not. The client assumed one. The login goes to the same scheme, host
   and port only.
6. `registry_image_test.clj` has a registry that sends uploads elsewhere, one that answers
   with other bytes, one that never answers and one that stops in the middle.
7. `suite_test.clj`: an adapter is closed after checks that pass, throw or fail an
   assertion.
8. A run of the command in front of a real `registry:3` (3.1.5), in a container that only
   this machine reached. With the registry's login, all 11 image registry checks passed.
   With a wrong one, eight failed and one was unrun. The two that need no working login
   passed. This run is by hand, not CI.
   It was before changes 6 to 10, and is not repeated.
9. The first such run failed 7 of the 11, because a pull sent no `Accept`. The gateway
   tests' stand-in now answers as the registry does, and the old client fails against it.

## Deployment Plan

Merge to main. Nothing calls the suite but the command.

## Related Issues/PRs

1. #2734: the contract and its delivery list.
2. #3258, #3408: the registry gateway.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
