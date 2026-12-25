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
executor delivers, refuses to start without a usable one, and prints one EDN evidence line per request. On the
runtime's stop signal it drains and prints a last line with the request count, so release can tell whether it
read every line (#3359). Stacked on #3329.

## Motivation

A governed capsule's agent CLI holds a run-scoped token in place of the provider key; a sidecar gateway holds
the key (operator decision, 2026-12-24). With this PR the gateway program is complete and can run under
babashka in its sidecar. The OCI executor starts it in a later PR.

### Size

This PR is 650 reportable lines against #3329, 50 over the 600-line budget. The reviewed server and entry point
came to 476. Three later commits added the rest:

1. The drain on the stop signal (N11-delta-2 §5.8.10), 98 lines: `drain!`, the request and line count in
   `start!`, the `:drain-ms` check, and their tests.
2. The fix for two paths that started a request and wrote no line, 27 lines: a relay thread that cannot start,
   and a failure answer that throws, with their tests.
3. The fix for three review findings, 49 lines: `counted`, which keeps an evidence write that throws an
   `Exception` from reaching http-kit or costing the capsule its answer, and `drain!` reading the clock before the
   tally, with their tests.

Tests are 418 of the 813 lines added under `components`, before the budget's exclusions. All three commits
change `server.clj`, which this PR adds, and the later two fix code the earlier ones added, so none can move to
a PR of its own without the code it changes. Only the docstrings could have been cut to fit, and they say what
each path guarantees.

MINIFORGE_PR_BUDGET_OVERRIDE: the drain and two later fixes to the server, each kept with the code it changes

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
      A relay thread that cannot start gets a `502` and its line, `gateway-error`. So each request the server
      counts as started writes one line, and `drain!` never waits out `:drain-ms` for a run that lost nothing.
      http-kit runs `:on-open` within `as-channel` for an HTTP request, so a request whose capsule disconnected
      first still starts its relay, which the close interrupts.
   4. `relayed!`: a failure inside the gateway (`gateway-error`) gets the gateway's own `502` when nothing was
      sent yet. Once a response is under way it gets the interrupted event and close, so an open stream never
      looks complete (§7.1, §5.8.7). A failure answer that throws too closes the channel, so `relayed!` always
      returns an outcome for the evidence line. Every send, the failure's included, goes through one wrapper that
      marks the gateway's own close before http-kit's `:on-close` runs, so that close is not logged as
      `client-closed`.
      A send http-kit rejects before the gateway has closed the response is logged as `client-closed`: http-kit
      rejects a send on a channel the client closed, and runs `:on-close` after releasing its lock, so that
      callback can come after the gateway's closing send.
   5. `start!`: http-kit on the gateway port at the bind address, with the request body bound and no `Server`
      header. It counts in a tally each request that starts and, through `counted`, each evidence line written,
      a write that throws included. `counted` returns nil for a write that throws an `Exception`, so the
      refusal, local-route and relay-start handlers still answer the capsule, and no exception reaches http-kit,
      which would log the request's method and path (§5.8.10). An `Error` is counted and thrown.
   6. `drain!`: waits up to `drain-ms` until every request that started has had its line written, then prints
      `{:model-gateway/drained true :model-gateway/requests N}`. With a request still in flight at the deadline
      it prints nothing, so release finds no drained line and marks the evidence missing (#3359). Each check
      reads the clock before the tally, so a request that ends during the last 10 ms wait, after the deadline,
      still leaves no drained line. Counting a
      write that throws makes N exceed the lines release reads, which it reports as `:count-mismatch`. http-kit's
      `server-stop!` does not wait for an `as-channel` response (measured under babashka 1.13.231: it returned
      after 1 ms with one pending), so the gateway counts requests itself.
2. `main`, new:
   1. `await-secret!`: waits for the secret file in the tmpfs, reads it once and deletes it. A file that does
      not parse gives nothing, and the parse error is not printed, since its message could quote the file.
   2. `context`: the relay context, with the redactor and the backend's `:stream-interrupted` event carrying the
      catalog message. A value the redactor refuses (under 16 bytes, #3325) gives `{:refusal :value-too-short}`,
      and a value of whitespace alone, however long, gives `{:refusal :value-blank}`; neither gives a context.
   3. `-main`: starts the server and prints the ready line, or prints the system catalog's reason (`no-secret`,
      `value-too-short`, `value-blank`, `drain-ms-invalid`) on stderr and exits 1. The gateway never starts without
      a redactor.
      Before the ready line it adds a JVM shutdown hook, which the runtime's stop signal (SIGTERM) runs: it stops
      the server and calls `drain!` with the config's `:drain-ms`. bb runs as PID 1 in the gateway image,
      and a shutdown hook runs on `podman stop` (measured on Podman 5.8.3). Stopping the server closes any request
      still in flight, so its line gives `client-closed` even when the capsule had not closed it; release removes
      the capsule first, so by then its client is gone.
   4. `config-problem`: `:drain-ms-invalid` unless the config's `:drain-ms` is a positive integer. The executor
      writes it from the backend's declaration (backends.edn's `:gateway :drain-ms`), and the program has no value
      of its own, so `-main` checks it first and does not start without it, printing the system catalog's reason.
   5. `interrupted-event`: the event's data as one line of JSON (cheshire, bundled in babashka), so no message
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
   rejected after the gateway's own close does not. `drain!` prints the count at once with nothing in flight,
   prints it once a request in flight writes its line, and prints nothing when one is still in flight at its
   deadline, or ends during the last wait after it. `counted` returns nil and counts the line for a write that
   throws an `Exception`, and counts and throws an `Error`. A server from `start!` counts a `:local` request and
   a refused one whose line write throws as two started and two written, with one line printed. With every write
   throwing, a refused request still gets `403`, a local route `204`, and a relay thread that cannot start `502`.
   A request in flight when the server stops gets its line, with reason `client-closed`, before the drained line
   counts it: stopping http-kit closes the pending channel, and its `:on-close` interrupts the relay. A relay
   thread that cannot start gives one `gateway-error` line and a closing `502`; a relay failure whose `502`
   answer throws as well gives one `gateway-error` line and closes the channel.
   These mutants each failed the tests: a line counted only when its write succeeds, a request start not counted,
   no wait for a request in flight, a drained line printed at the deadline, an `:on-close` that does not interrupt
   the relay, no catch for a relay thread that cannot start, no `502` after it, no catch for a failure answer
   that throws, no close after it, the completion check before the deadline check in `drain!`, no catch in
   `counted`, a catch of `Throwable` there, and no count there.
3. Entry point: a config whose `:drain-ms` is missing, zero, negative, fractional or a string does not start, and
   5000 does; the secret file is read once and deleted, a missing or unparseable one gives nothing; the
   context carries the interrupted event and the redactor; a blank or short value gives no context, and neither
   do sixteen spaces or a longer mix of whitespace; each reason
   the gateway does not start has operator text.
4. By hand, under babashka 1.12.217, against a local fake upstream: an event stream arrived in whole events, each
   redacted, with `Set-Cookie` dropped, and one evidence line with the route label.

## Deployment Plan

No runtime change: nothing starts the gateway yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec. #3359 adds the drain and the drained line this PR implements.
2. #3325 — request and response rules; #3329 — the relay; this PR is stacked on #3329.
3. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.
4. #3348 — the sidecar's release, which stops the sidecar and checks the drained line.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
