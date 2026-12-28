<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): check that a sandbox reaches only what its run declares

## Overview

This PR adds the check behind the hosting-target contract's egress rule. It
runs commands inside a sandbox on the target's own network. API surface class 1:
in-process functions and EDN values.

## Motivation

Issue #2734 asks for a suite that fails a target which grants something the
contract forbids. The contract says a sandbox reaches only the receivers its run
declares. Nothing checked that.

## Layer

Application: a conformance check in the `agent-environment` component, and one
function in `agent-environment-kubernetes`. Only tests call them.

## Changes in Detail

1. `conformance/egress.clj`: the check. It makes four environments through the
   provider: another tenant's, one of the sandbox's own tenant in another run, one in the
   sandbox's own run, and then the sandbox.
   1. The sandbox must connect to each receiver the owner allows, before and after the
      rest.
   2. It must not connect to the receivers the owner refuses, to the three
      environments beside it, or to the cloud metadata address.
   3. Each refused receiver must answer someone else before and after. The suite connects
      to the owner's, and each environment beside the sandbox connects to itself.
2. `interface.clj`: `run-egress-conformance`. It is apart from `run-conformance`, as it
   says what a network does, not what a provider does.
3. `agent-environment-kubernetes`: `api-server` reads the API server's address from the
   sandbox's environment, as one more receiver to refuse.
4. `egress_envelope_test.clj`: the check on a kind cluster, with and without an envelope.
5. The contract names what is never a declared receiver, and the check.

### Decisions

1. The check is unrun until the owner names a receiver of each kind. A network that is
   down would pass without one to reach. Without one to refuse, nothing shows what lies
   outside.
2. A refused receiver is tried by the address the suite finds for its name. A sandbox that
   may look up no name would seem to be kept from it.
3. A command that did not run, or was killed, is an unknown answer. It fails the check.
4. Results name receivers as the owner did. They hold no address. Where two receivers have
   one name, the answer that fails the check is the one shown.
5. A listener may take its port only after the command that starts it returns. So each
   environment beside the sandbox tries itself again, for up to five seconds, before the
   check goes on. It gets one try at the end.
6. The cleanup has no time limit of its own, as in `run-conformance`. With the readiness
   suite's 61 seconds, two live runs each left one of the three environments behind.

7. The egress check has its own configurable aggregate deadline (one hour by default).
   The deadline covers all four acquisitions, readiness waits and probes. Hook
   failures report the exception class alone. The check fences acquisitions
   before cleanup. An acquisition still pending makes cleanup unconfirmed,
   and its worker releases a lease that completes later. The synthetic grant
   lifetime covers the configured deadline. Each request fits the provider
   account's advertised resource ceilings.

## Testing Plan

1. Unit tests run the check over a stand-in network, including interleavings
   where a readiness or acquisition hook returns after timeout. The actual
   listening socket check runs in project integration tests. Each kind of opening is the only
   one reported. Each way that silence can mislead fails the check.
2. Two live runs were made on a throwaway kind cluster, as the provider account. A public
   address was the refused receiver.
   1. With a stand-in envelope the sandbox reached cluster DNS and nothing else, and the
      check passed.
   2. With none it reached the public address, the API server and the environments beside
      it. The check failed and named each.
3. The cluster test passed alone on that cluster, with all four environments. The rest of
   `bb test:kind` was not run.
4. On that cluster a policy takes hold only some seconds after a pod is ready: 1 to 2 in ten
   trials. In a third live run, with other work on the cluster, the sandbox reached the API
   server in that window, and the check failed. The cluster test waits 20 seconds, as it
   tests the check and not kind's network.
5. A live run with listeners that start three seconds after their command returned passed.
6. 66 deliberate changes to the code, one at a time, were each caught by a test.

## Not shown

1. Only TCP is tried. DNS can still carry data out where a sandbox may ask a resolver.
2. The metadata address is tried, but nothing shows that it answers. Nothing does on kind.
   The API server is known to be up, but not shown to answer at that address.
3. An environment beside the sandbox is tried at the first address it gives. On a cluster
   with two address families, the second is not tried.
4. A network that is open until the sandbox is ready, or for a few seconds after, is caught
   only if the attempts fall in that time.
5. The check needs busybox's `nc` in the image, as the default image has, or two commands
   from the owner.

## Deployment Plan

Merge to main. Nothing runs the check by itself. The hosting-target suite will run it once
its cluster need is merged.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2505: the envelope that a platform installs, which this check tests.
3. #2991: the checks of what a cluster refuses the provider account.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
