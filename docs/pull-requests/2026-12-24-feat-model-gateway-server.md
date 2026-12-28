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
read every line (#3359). It builds on #3329, now merged.

The listener is API surface class 2, first-party cross-language (rule 332, API-001), as `http/server`'s namespace
docstring states:

1. Wire: the provider's own JSON and SSE protocol, relayed, not defined here. A declared `:local` route is
   answered `204` with no body, and a refusal with the gateway's own status and text (§5.8.1, §5.8.5).
2. Consumers: the agent CLI in the capsule, which reaches the listener through its base-URL variable (§5.8.3).
3. Compatibility: it follows the provider's API for the routes the backend's declaration lists (§5.8.1).
4. Authentication: the run-scoped gateway token, in the declared client header (§5.8.3, §5.8.5).

## Motivation

A governed capsule's agent CLI holds a run-scoped token in place of the provider key; a sidecar gateway holds
the key (operator decision, 2026-12-24). With this PR the gateway program is complete and can run under
babashka in its sidecar. The OCI executor starts it in a later PR.

### Size

This PR is 1051 reportable lines against main, 451 over the 600-line budget. The reviewed server and entry point
came to 476. Ten later commits and the Annex A edit added the rest:

1. The drain on the stop signal (N11-delta-2 §5.8.10), 98 lines: `drain!`, the request and line count in
   `start!`, the `:drain-ms` check, and their tests.
2. The fix for two paths that started a request and wrote no line, 27 lines: a relay thread that cannot start,
   and a failure answer that throws, with their tests.
3. The fix for three review findings, 49 lines: `counted`, which keeps an evidence write that throws an
   `Exception` from reaching http-kit or costing the capsule its answer, and `drain!` reading the clock before the
   tally, with their tests.
4. The boundary that keeps a request's failure from reaching http-kit, whose logger names the request's method and
   path (§5.8.10), 134 lines: `request-count`, the catch in `start!` and on the relay thread, http-kit's error and
   warning loggers, and their tests.
5. The server tests wait on events, not on fixed sleeps, 9 lines net of 51 changed: `accepted` joins the relay
   thread before it reads the evidence entries, the drain test's tally changes on its second read, and a stubbed
   upstream that never answers waits on a latch until it is interrupted.
6. The catch on the relay thread for a relay whose failure answer and channel close both throw, 40 lines: the
   catch in `handler`, the docstrings, and its test.
7. The project test that runs the gateway program and stops it with SIGTERM, 115 lines: only it runs `-main` and
   its shutdown hook.
8. The Annex A edit, with this doc's updates, 18 lines.
9. The fix for two review findings, 67 lines: the dependencies the component's namespaces require, and a `205`
   sent whole, with their tests and §5.8.7 item 7's text.
10. The fix for one review finding, 22 lines: a first send that throws gets the gateway's `502`, not a body-only
    `200`, with its test.
11. The listener's API surface class in `http/server`'s namespace docstring (rule 332), 12 lines.

Tests are 605 of the 1086 lines added under `components`, and the 146 under `projects` are the new test, before the
budget's exclusions. Commits 1 to 4 and 6 change `server.clj`, which this PR adds; 2, 3, 4 and 6 fix code the
earlier ones added; 5 changes only the tests of that code, and 7 tests `-main`, which this PR adds. 9, 10 and 11
answer this PR's review: 10 fixes `server.clj`'s send wrapper, in 9 the dependencies are this PR's requires, and
the `205` fix, though in #3329's relay, needs this PR's server to show and test the fault through the real
listener, and 11 documents the listener this PR adds. None can move to a PR of its own without the
code it changes or tests. Only the docstrings could have been cut to fit, and they
say what each path guarantees.

MINIFORGE_PR_BUDGET_OVERRIDE: the drain, six later fixes and two test commits, each kept with the code it covers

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
      first still starts its relay, which the close interrupts. On the relay thread, where no caller catches, a
      line that cannot be built or written gives only the `listener-logger` line and then the request's count,
      so the line is out before `drain!` can count the request. A relay whose failure handling throws in turn,
      as when its `502` answer and then the channel's close both throw, still gets its `gateway-error` line and
      its count: the relay thread catches any `Throwable` from `relayed!`, so no stack trace is printed there.
   4. `relayed!`: a failure inside the gateway (`gateway-error`) gets the gateway's own `502` when nothing was
      sent yet. Once a response is under way it gets the interrupted event and close, so an open stream never
      looks complete (§7.1, §5.8.7). A failure answer that throws too closes the channel, so `relayed!`
      returns an outcome for the evidence line; when that close throws as well, `relayed!` throws, and
      `handler` writes the line. Every send, the failure's included, goes through one wrapper that
      marks the gateway's own close before http-kit's `:on-close` runs, so that close is not logged as
      `client-closed`.
      A send http-kit rejects before the gateway has closed the response is logged as `client-closed`: http-kit
      rejects a send on a channel the client closed, and runs `:on-close` after releasing its lock, so that
      callback can come after the gateway's closing send.
   5. `start!`: http-kit on the gateway port at the bind address, with the request body bound and no `Server`
      header. It counts in a tally each request that starts and, once per request (`request-count`), its
      evidence line. `counted` calls that count once a write is written or has thrown an `Exception`, and
      returns nil for the latter, so the refusal, local-route and relay-start handlers still answer the capsule.
      It leaves an `Error` uncounted for the catch that ends it, so every path writes its line before it counts.
      Whatever else a
      request throws, an `Error` from the write or an `Exception` from building the line or from `request/check`,
      ends at a catch of `Throwable` around the handler: the capsule gets `500` `gateway-error` with no request
      detail, the `listener-logger` line and then the request's count are made, and no evidence line is written,
      so release reports `:count-mismatch`. Nothing reaches http-kit, whose default error logger prints the
      request's method and path and the exception's trace (§5.8.10). Its `:error-logger` and `:warn-logger` are
      `listener-logger`s all the same, which write one stderr line from the system catalog naming only the
      exception's class.
      babashka 1.13.231's `run-server` takes both options; with `:error-logger` set, a handler that throws gets
      the logger called and nothing else on stderr.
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
3. Catalogs: `:stream-interrupted` for the capsule; `system.edn` for the operator, with `:listener-error` and
   `:listener-warning` naming only an exception's class.
4. `program-files` lists the new sources and `system.edn`; the interface test allows `cheshire.`.
5. `tests/graalvm_compatibility_test.clj`: `bb test:graalvm` runs the server and entry-point tests.
6. `specs/normative/N11-delta-2-egress-control.md`, Annex A: the model gateway bullet adds the HTTP server and the
   entry point to the component's contents, and says no sidecar runs the program yet. The drain sentence now says
   the program stops on the stop signal and prints its drained line with the count, and that no release yet stops
   a sidecar before reading its output.
7. `components/model-gateway/deps.edn` declares `cheshire/cheshire` 5.13.0 and `http-kit/http-kit` 2.9.0, which
   `main` and `http/server` require. babashka bundles both, and the JVM needs them declared.
8. `http/relay`: `bodyless-statuses` adds `205`, so an upstream `205` goes out in one closing send with a nil body,
   whatever its media type, and is never streamed. babashka 1.13.231's server ends a `205` after its head, so a
   `205` relayed as a stream was logged as `client-closed`. The bodyless relay test is renamed for the three
   statuses. N11-delta-2 §5.8.7 item 7 and EG.36 cover the `205`, and item 7 records what each babashka's server
   sends for one.
9. `http/server` `relayed!`: a response is under way once http-kit accepts a send, so the status is recorded after
   the send returns true. http-kit marks a head sent only after encoding it, so a first send that throws, or that
   http-kit rejects, has written nothing. A failure after it gets the `502` with `gateway-error`, as §7.1 says,
   not the interrupted event, which http-kit would send as a body-only `200`.

## Testing Plan

1. The server and entry-point tests pass on the JVM and under babashka. The server and relay tests also pass under
   babashka 1.13.231, the gateway image's, run in that image. No server test sleeps for a set time: the test
   thread waits on a promise or a thread's end, each bounded, and a stubbed upstream blocks its relay thread, a
   daemon, until it is interrupted.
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
   deadline, or ends during the last wait after it. `counted` counts a write that succeeds, returns nil and
   counts the line for a write that throws an `Exception`, and throws an `Error` uncounted. A server from
   `start!` counts a `:local` request and a refused one whose line write throws as two started and two written,
   with one line printed. With every write throwing, a refused request still gets `403`, a local route `204`, and
   a relay thread that cannot start `502`.
   A request in flight when the server stops gets its line, with reason `client-closed`, before the drained line
   counts it: stopping http-kit closes the pending channel, and its `:on-close` interrupts the relay. A relay
   thread that cannot start gives one `gateway-error` line and a closing `502`; a relay failure whose `502`
   answer throws as well gives one `gateway-error` line and closes the channel, and one whose `502` answer and
   close both throw gives one `gateway-error` line and one count. A request's count called three
   times counts once. On a refused request whose path holds the fake token, an `Error` from the evidence write,
   and an `Exception` from building the line, each give `500`, one started and one written, no line, and the
   exception's class on stderr. The token appears nowhere on stderr, captured both at `System/err` and at the root
   `*err*`, though the `Exception`'s message holds the path. The same holds for a line the relay thread cannot
   build. On each of these three paths, stderr already holds the class when the request is counted: the relay
   thread's test reads it in the count callback, and the boundary's in a watch on the tally. Each of the error
   and warning loggers `start!` passes http-kit writes the class and not the request.
   These mutants each failed the tests: a line counted only when its write succeeds, a request start not counted,
   no wait for a request in flight, a drained line printed at the deadline, an `:on-close` that does not interrupt
   the relay, no catch for a relay thread that cannot start, no `502` after it, no catch for a failure answer
   that throws, no close after it, the completion check before the deadline check in `drain!`, no catch in
   `counted`, a catch of `Throwable` there, and no count there; a request counted on every call; the exception
   itself in the logger line; no boundary catch in `start!`, no count there, and `502` in place of `500`; no
   `:error-logger`, and no `:warn-logger`; no count in the relay thread's catch, no catch there, and the count
   made there before the line; the count made before the line at the boundary; `counted` counting an
   `Error` in a `finally`; and no catch around `relayed!` on the relay thread.
3. Entry point: a config whose `:drain-ms` is missing, zero, negative, fractional or a string does not start, and
   5000 does; the secret file is read once and deleted, a missing or unparseable one gives nothing; the
   context carries the interrupted event and the redactor; a blank or short value gives no context, and neither
   do sixteen spaces or a longer mix of whitespace; each reason
   the gateway does not start has operator text.
4. Process (`projects/miniforge/test/.../main_process_integration_test.clj`): the files `program-files` lists,
   copied from the classpath into a program directory, run as the sidecar runs them, `bb -cp <dir> -m
   ai.miniforge.model-gateway.main <config>`. After the ready line a request goes to a listener that never
   answers, and the test sends SIGTERM through the process handle, since `Process.destroy` also closes the test's
   end of the child's stdout. The output is the ready line, the request's `client-closed` line, and then
   `{:model-gateway/drained true :model-gateway/requests 1}`; stderr never holds the fake value. It passes under
   babashka 1.12.217 on the host and 1.13.231 in the gateway image, in 131 to 191 ms, and on the JVM, starting the
   host's babashka, in 322 ms. Three mutants, run only in the gateway image, each failed it: no shutdown hook, the
   drain before the stop, and no stop.
5. By hand, under babashka 1.12.217, against a local fake upstream: an event stream arrived in whole events, each
   redacted, with `Set-Cookie` dropped, and one evidence line with the route label.
6. Review fixes. Through the real listener, an upstream `205` typed `text/event-stream`, with an event in its body,
   reaches the capsule as a `205` with `Content-Length: 0` and no body, and its line has no reason. The relay test
   sends a `205` of either type in one closing send with a nil body. With `205` out of the set, both fail on the JVM
   and under babashka 1.13.231 in the gateway image, where the line's reason is `client-closed`. The server and
   relay tests pass in that image, 44 tests and 447 assertions. The main, server, relay and interface tests pass
   from `components/model-gateway` on its own classpath, 51 tests and 514 assertions; with the previous deps.edn
   that run cannot load `org.httpkit.server`. A first send that throws, followed by a fallback http-kit accepts,
   gives one closing `502` with `gateway-error` and that outcome. With the status recorded before the send, the
   test fails on the JVM and in the gateway image: the outcome is `200`, and the one send is the interrupted
   event.

## Deployment Plan

No runtime change: nothing starts the gateway yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec. #3359, merged, adds the drain and the drained line this PR implements, and put
   Annex A on main; each gateway PR updates it for what it adds.
2. #3325, merged — request and response rules; #3329, merged — the relay, which this PR builds on.
3. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.
4. #3348 — starts and releases the sidecar; #3376 — makes its release stop the sidecar and check the drained line.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
