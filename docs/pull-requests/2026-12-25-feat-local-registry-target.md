<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: miniforge's registry gateway as a hosting-target adapter

## Overview

A target file can name `ai.miniforge.hosting-target.local-registry/image-registry`, and the
suite then checks miniforge's registry gateway in front of a registry the file gives. Part
of #2734. The client that pushes and pulls came first, in #3485.

## Motivation

The gateway passed the registry checks in its own tests, in front of a stand-in. Nothing let
an owner run those checks on the gateway and a registry of their own.

## Layer

Application: the `hosting-target` component, which only qualification runs use. No shipped
product changes.

## Changes in Detail

1. `local_registry.clj` is new. Each check gets two new gateways on this machine, and the
   ones before stop. The second is the other host that a credential must not work at.
2. `local.clj` and `suite.clj`: adapters from the new namespace count as miniforge's own.
3. The gateways under test wait 30 seconds for the registry, and the client 60 for an
   answer. `registry.edn` has both.
4. An adapter can return `:close!`, and the suite calls it after the need's checks. This
   adapter stops its last two gateways there. When the checks and `:close!` both throw,
   the report names what the checks threw. A fatal error in either ends the run, and so
   does an interrupt, also when another exception holds it. Both gateways are stopped
   even when stopping one fails. An interrupt inside a check ends the run too:
   `conformance/run` throws it on, where it recorded a failed check before.
5. `registry-gateway` has a new interface function, `host`: what clients call a gateway.
   The adapter asked each gateway's `probe` before, which needs the registry.
6. The file with the registry's login can end in a line's end. Any other space in it is
   part of the login. The adapter does not open when the file has no colon. A URL is not
   fetched.
7. `registry-scope`'s check of names that no run owns used the fixed name `app` at the
   registry's top level. It now uses the run's id there. The registry's owner puts an
   image at each such name, which could have replaced one that the registry held. For the
   same reason, a credential whose prefix is not its run's fails its check, and nothing is
   pushed with it. A check asks for the registry's host once, before any credential's
   lifetime starts.
8. An adapter's function can have the schema of its settings in its metadata. A target
   file that does not match it is refused when it is read, and the error names the key.
   This adapter has one, so a missing or misspelled setting runs no check. An adapter with
   a schema gets an empty map when the file gives no settings.
9. `hosting-target-contract.md` and `local.edn` say how a target names the adapter.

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
   connects to each gateway: none listens after the next check starts, or after `:close!`,
   also when stopping them throws.
2. With a login the registry does not take, the checks that use a credential fail. One such
   login is the right one with a space after it. A login without a colon, and a URL in
   place of a file, open no adapter.
3. `local_target_integration_test.clj`: without a URL, the adapter runs nothing. With one
   that no registry can have, every check fails in the suite's report. `interface_test.clj`
   does the first with an owner's adapter and a misspelled key. It also reads which
   settings an adapter gets when the file gives none.
4. `suite_test.clj`: an adapter is closed after checks that pass, throw or fail an
   assertion. When closing it fails too, the report names the first failure. A fatal error
   is never reported as a failed check. `conformance`'s own test does the same for an
   interrupt inside a check, and no later check runs.
5. `registry-scope`'s `conformance_test.clj`: two runs of the checks share no name that the
   registry's owner puts an image at. A registry that gives every run one prefix gets no
   image, nor one that gives it only to the second credential of a check. No check asks for
   the host twice, or after its first credential.
6. A run of the command in front of a real `registry:3` (3.1.5), in a container that only
   this machine reached. With the registry's login, all 11 image registry checks passed.
   With a wrong one, eight failed and one was unrun. The two that need no working login
   passed. The run was by hand, not in CI. The client and changes 3 to 8 are newer than it,
   and it was not repeated.

## Deployment Plan

Merge to main. Nothing calls the suite but the command.

## Related Issues/PRs

1. #2734: the contract and its delivery list.
2. #3258, #3408: the registry gateway.
3. #3485: the client that pushes and pulls.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
