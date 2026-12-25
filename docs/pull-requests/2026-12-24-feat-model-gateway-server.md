<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(model-gateway): the gateway's server and entry point

## Overview

Adds the model gateway's HTTP server and its entry point, which complete the program the gateway sidecar runs
(N11-delta-2 §5.8). The server listens for the capsule, answers refusals and the `:local` route at once, and
relays every accepted request on its own thread through #3329's relay. The entry point waits for the secret the
executor delivers, refuses to start without a usable one, and prints one EDN evidence line per request. Stacked
on #3329.

## Motivation

A governed capsule's agent CLI holds a run-scoped token in place of the provider key; a sidecar gateway holds
the key (operator decision, 2026-12-24). With this PR the gateway program is complete and can run under
babashka in its sidecar. The OCI executor starts it in a later PR.

## Changes in Detail

1. `http/server`, new:
   1. `http-client`: `java.net.http`, verifying certificates against the JDK's roots, following no redirect.
   2. `java-transport`: sends a request map and returns status, headers (HTTP/2 pseudo-headers left out) and the
      body stream. Each request carries a timeout on the upstream's response headers (`upstream-http-request`),
      `:response-timeout-ms` in the config or ten minutes, since a response that is not streamed sends its
      headers only when the completion is done. Its expiry throws, which the relay answers as
      `upstream-unavailable`.
   3. `handler`: `request/check` decides. A refusal gets `403` with its reason; a `:local` route gets its
      declared response; an accepted request is relayed on its own thread. Each request gets one evidence entry:
      the route label (`request/route-label`), status, reason and duration. The client's method, path and query
      never reach it, since a capsule could put the token there. When the capsule closes the channel before the
      gateway does, `closed-by-client!` interrupts the relay thread, which ends its wait for the upstream's
      headers or body; the relay then closes the upstream body as it returns, and the one evidence entry records
      `client-closed`. `start-relay!` gives each relay a daemon thread of its own, not a pooled one, so a relay
      interrupted before it starts still reaches its evidence line and a late interrupt reaches no other request.
   4. `relayed!`: a failure inside the gateway (`gateway-error`) gets the gateway's own `502` when nothing was
      sent yet. Once a response is under way it gets the interrupted event and close, so an open stream never
      looks complete (§7.1, §5.8.7). Every send, the failure's included, goes through one wrapper that marks the
      gateway's own close before http-kit's `:on-close` runs, so that close is not logged as `client-closed`.
      A send http-kit rejects before the gateway has closed the response is logged as `client-closed`: http-kit
      rejects a send on a channel the client closed, and runs `:on-close` after releasing its lock, so that
      callback can come after the gateway's closing send.
   5. `start!`: http-kit on the gateway port at the bind address, with the request body bound and no `Server`
      header.
2. `main`, new:
   1. `await-secret!`: waits for the secret file in the tmpfs, reads it once and deletes it. A file that does
      not parse gives nothing, and the parse error is not printed, since its message could quote the file.
   2. `context`: the relay context, with the redactor and the backend's `:stream-interrupted` event carrying the
      catalog message. A value the redactor refuses (under 16 bytes, #3325) gives `{:refusal :value-too-short}`,
      and a value of whitespace alone, however long, gives `{:refusal :value-blank}`; neither gives a context.
   3. `-main`: starts the server and prints the ready line, or prints the system catalog's reason (`no-secret`,
      `value-too-short`, `value-blank`) on stderr and exits 1. The gateway never starts without a redactor.
   4. `interrupted-event`: the event's data as one line of JSON (cheshire, bundled in babashka), so no message
      can break the frame.
3. Catalogs: `:stream-interrupted` for the capsule; `system.edn` for the operator.
4. `program-files` lists the new sources and `system.edn`; the interface test allows `cheshire.`.
5. `tests/graalvm_compatibility_test.clj`: `bb test:graalvm` runs the server and entry-point tests.

## Testing Plan

1. The server and entry-point tests pass on the JVM and under babashka.
2. Server: a refusal is answered at once and logged without headers; the `:local` route is answered without a
   credential; evidence never holds the client's path or method; an accepted request with a query holding the
   token is relayed with its query and logged as `POST /v1/messages` without it; a failure inside the gateway
   gets `502` before anything is sent and the interrupted event after a stream's headers; an upstream that
   accepts and never answers fails the transport with `HttpTimeoutException` at the configured timeout; a
   capsule disconnect, before or after the relay starts, interrupts the relay and gives one `client-closed`
   entry, and the gateway's own close is not taken for one, after a response or after a failure inside the
   gateway, with or without a response under way; the fake channel's closing send calls `:on-close`, as
   http-kit's does. A closing send rejected with `:on-close` arriving after it gives `client-closed`, and a send
   rejected after the gateway's own close does not.
3. Entry point: the secret file is read once and deleted, a missing or unparseable one gives nothing; the
   context carries the interrupted event and the redactor; a blank or short value gives no context, and neither
   do sixteen spaces or a longer mix of whitespace; each reason
   the gateway does not start has operator text.
4. By hand, under babashka 1.12.217, against a local fake upstream: an event stream arrived in whole events, each
   redacted, with `Set-Cookie` dropped, and one evidence line with the route label.

## Deployment Plan

No runtime change: nothing starts the gateway yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec.
2. #3325 — request and response rules; #3329 — the relay; this PR is stacked on #3329.
3. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
