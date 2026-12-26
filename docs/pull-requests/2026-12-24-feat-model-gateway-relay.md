<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(model-gateway): relay an accepted request and its response

## Overview

Adds the model gateway's relay: `relay!` sends a request the gateway accepted to the upstream with the
credential header swapped in, then relays the response back to the capsule under N11-delta-2 §5.8.6 and
§5.8.7. It builds on the pure rules in #3325. The HTTP server and entry point that call `relay!` come in the
next PR.

## Motivation

A governed capsule's agent CLI holds a run-scoped token in place of the provider key; a sidecar gateway holds
the key (operator decision, 2026-12-24). The relay is the part of the gateway that talks to the upstream and
decides what of the response the capsule sees: every echo of the key is replaced by the token, a cut stream
never looks complete, and a refused or failed response carries none of the upstream's body.

## Changes in Detail

1. `http/relay`, new:
   1. `upstream-request`: the request's method, path, query and body, with `request/upstream-headers`.
   2. `streamed!`: a `text/event-stream` response goes out in whole events. The relay holds the current
      event's bytes until the blank line that ends it (CRLF, LF or CR line ends), up to the context's
      `:max-event`, then redacts the event and sends it as one chunk. A CR at the end of a read ends its line at
      once, as an SSE parser reads it, so an event ending in CR is sent without waiting for the next read. An
      event's size is its bytes without CR or LF (`sse/event-size`), as #3359 defines it, so one
      event has one outcome whatever its line ends and wherever the upstream split its reads. Line ends that
      open an event, such as an extra blank line between events or the LF completing a CR already sent, are sent
      with that event. Events
      are measured in order: the whole events before one past the bound are sent, and then the stream is
      interrupted. A cut upstream, an event past the bound, or a body that ends cleanly inside an event drops
      the partial event and ends the response with the context's interrupted event. A stream that ends after a
      whole event ends cleanly. If the response head cannot be sent, the capsule has gone and the relay stops
      before reading the body. The unsent text is kept in one buffer that each read appends to, and
      `sse/split-events` scans only the new read and the 3 bytes before it, since a blank line is at most 4
      bytes, and carries the unfinished event's size from read to read. Each read therefore costs its own
      length, and an event that arrives in many small reads is not copied and rescanned on each one.
   3. `buffered`: any other response is read to its end, up to `:max-body`, decoded from gzip or deflate, and
      redacted, then sent whole. The decoding stream is closed when the read ends, the cap included. A body cut
      short, too large or undecodable gets the gateway's own `502` and none of the body, because http-kit cannot
      abort a body once its headers are out.
   4. `bodyless`: a `204` or `304` is sent with a nil body and its other headers, a `304`'s validators included
      (§5.8.7 item 7). Its body is not read, and its content coding and media type do not matter: a `304` can
      name a coding it does not apply. Measured with curl: http-kit in babashka 1.12.217 adds `Content-Length:
      0` to a `204` whose body is an empty array, and 1.13.231's, the gateway image's, writes no length for
      either status with a nil body.
   5. `relay!`: sends a `204` or `304` with `bodyless` before anything else, then picks between streaming and
      buffering by `response/plan`, refuses what the plan refuses with `502`, answers an unreachable upstream
      with `502`, and returns the status and reason for the request's evidence line.
   6. `gateway-response`: the gateway's own response, with the reason in `X-Miniforge-Egress-Refused` and
      catalog text that quotes nothing from the upstream.
2. `sse`, new: the event framing `streamed!` uses, in its own namespace so `http/relay` keeps three layers.
   `event-ends` finds blank lines from a given index, `event-size` measures an event, and `split-events`
   combines them for one read. `program-files` lists it.
3. `messages` and `config/model-gateway/messages/en-US.edn`: the gateway's catalog, loaded through the shared
   `messages` component. `program-files` lists the catalog and the two `messages` component files, so the
   sidecar has them; the interface test now reads `ns` forms from `.clj` entries only.
4. `deps.edn` files: the component gains `resources` and the `messages` dependency. `bb.edn`'s `miniforge` task
   lists `components/model-gateway/resources` beside its `src`.
5. `tests/graalvm_compatibility_test.clj`: `bb test:graalvm` runs the relay tests under babashka.
6. `projects/miniforge/test/.../http/relay_split_integration_test.clj`: the sweep that splits each redaction form
   at every point `split-points` gives, 386 relays. It runs in `bb test:integration`, not with the brick's tests,
   because its margin under polylith.mdc's 100 ms line is too thin on the host that runs pre-commit. Timings from
   2026-12-25, each process running the sweep once cold and then five times warm:
   1. babashka 1.12.217 on the host, an Apple M1 Max with 10 cores, at a load average of 87 to 113 with four JVM
      jobs of the shared queue running: cold 57 to 70 ms in eight processes and 163 ms in a ninth; warm 43 to
      93 ms, except that ninth process at 87 to 189 ms and one run of another at 149 ms.
   2. babashka 1.13.231 in the gateway image, on a podman machine with 5 CPUs, four processes: cold 21 to 39 ms,
      warm 16 to 35 ms.
   3. The JVM, through the shared queue: 30.7 ms and 37.7 ms, in two runs, each after the plain test run.

   On the host, the sweep's typical 45 to 70 ms passes 100 ms under the load the host usually has. The brick keeps one
   split per form, before its last byte, which `bb test:graalvm` runs under babashka too: 1.5 to 2.8 ms on the
   host. The brick's context builds its redactor once (`redactor-for`, memoized); before that, the sweep took
   388.8 ms on the JVM. The `:integration` alias of `projects/miniforge/deps.edn` gains the model gateway's test
   directory for the relay test's helpers, which are now public, and `test_runner_test`'s list of that alias's
   roots gains it too.
7. `specs/normative/N11-delta-2-egress-control.md`, Annex A: the model gateway bullet adds the relay, which nothing
   but its tests calls.

## Testing Plan

1. The relay tests pass on the JVM and under babashka.
2. Streams: a complete stream passes byte for byte apart from redaction; a cut stream, an event past the
   bound, and a clean end inside an event each end with the interrupted event after the last whole event,
   with LF, CR and CRLF line ends; an oversized event whose end arrives in the same read, and an oversized
   unfinished event after whole ones in the same read, are not sent while the whole events before them are;
   each line ending ends an event; every redaction form split across two chunks reaches the client as the
   token's form, split before its last byte in the brick and at every sweep point in the project test; an
   event reaches the client before the relay reads the next chunk, ending in LF, CR, or a CR whose LF comes in
   the next read; that LF, in its own read or with the next event's start, leaves a 7-byte
   bound that the next 7-byte event fits, and an 8-byte event after it still interrupts; the same holds for
   extra blank lines between events, a blank line at the stream's start, and a CRLF that opens an event split
   across reads; an event at a 12-byte bound and one a byte over, with LF, CRLF and CR line ends and split in
   two reads at every point, each get one outcome; an event with no end stops the reads once it passes the
   bound; a capsule gone before the head is sent ends the relay with no body read; an event at a 13-byte bound
   and one a byte over, read in three parts with its CRLFCRLF split 0 to 4 bytes into the second, each get one
   outcome. Counting the line ends, or no bound on an unfinished event, fails the tests. Nine mutants of
   `split-events` and `streamed!` were run under babashka: no lookback, no carried size, a clean end with an
   unfinished event, no removal of sent text, a size not reset after an end, the rest measured to the wrong
   index, no bound on the rest, and a strict bound are each killed. A 1-byte lookback survives and is
   equivalent: the last byte of a line end is a line end itself. The cost itself has no test; Test Obligation
   48's split tests cover the correctness across reads.
3. Buffered bodies: cut short under `Content-Length` and chunked framing, and too large. For each of gzip and
   deflate (the zlib format), from real compressed data: a body that echoes the value is decoded and redacted; one
   cut short, and one that is not in that coding, get `502` `response-undecodable` with none of it sent; and one
   under the cap that decodes past it gets `502` `response-too-large`. Under babashka 1.13.231, a deflate branch
   that does not decode, and one that reads raw deflate without the zlib wrapper, each failed these tests. The
   decoder is closed after a whole read and after one over the cap. An unreachable upstream and a
   `206` get the gateway's own `502`. The upstream request carries the capsule's path, query and body; a query
   holding the token goes upstream unchanged. A `204` and a `304` with `ETag` and `Cache-Control` go out with a nil
   body, no `Content-Length` and both headers. A `304` naming `gzip` or the unsupported `br`, or
   `text/event-stream`, is sent the same way in one send, its validators kept and its coding dropped, with a body
   that throws if read.
4. Request shape, measured: Claude Code 2.1.332, the version the task image pins, sends
   `POST /v1/messages?beta=true` with the token in `Authorization: Bearer`, so routes match the path alone and
   the query is forwarded. Its other headers (`anthropic-beta`, `anthropic-version`, `x-stainless-*`,
   `x-claude-code-session-id`) pass through; its `accept-encoding` is removed by #3325's header rules.

## Deployment Plan

No runtime change: nothing loads the component yet.

## Related Issues/PRs

1. #3315 — N11-delta-2 §5.8 spec.
2. #3359, merged — defines an event's size without line terminators, and put Annex A on main; each gateway PR
   updates it for what it adds.
3. #3325, merged — the gateway's request and response rules.
4. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
