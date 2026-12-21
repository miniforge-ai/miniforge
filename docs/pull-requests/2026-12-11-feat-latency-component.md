<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(latency): power-of-ten latency buckets, spans on a caller's clock, and a call summary

## Overview

A small component for timing work wherever its speed matters. It buckets a duration in powers of ten, each
bucket named for what a person waiting feels: `:latency/instant` under 100 ms, `:latency/flow` under 1 s,
`:latency/attention` under 10 s, `:latency/waiting` under 100 s, and `:latency/away` beyond. It times a
thunk on a clock the caller passes in, and summarises a call's spans: the call's bucket, each part's time
and share, and the part that took the most. It keeps no state, reads no global clock and emits nothing; the
caller emits through its own port.

## Layer

Foundations: a new component, `latency`, depending on `malli` and `messages`. Base branch: `main`. No
existing brick changes. Nothing uses it yet; the readiness judge (#2511) is the first adopter, in a PR
stacked on #2775.

## Motivation

The readiness judge's calls need to be faster without losing quality, and the first step is knowing where
their time goes. The same question comes up wherever a person waits on miniforge, so the measuring lives in
one component instead of in the judge. Powers of ten match how waiting feels: a person notices each step up,
not a change within one bucket, so a part that moves a call across an edge is the one worth fixing.

## Changes in Detail

1. `resources/config/latency/buckets.edn`: the buckets as config (rule 007), each with the edge a duration
   must be below to fall in it, and `:latency/beyond` for the rest.
2. `schema`: `Bucket`, `Config` (closed; edges required, positive and ascending), `Span` and `Summary`.
3. `config`: the shipped config, read once and checked against `Config`. A bad config throws with a message
   from the catalog naming each failing key and why, through `malli.error/humanize`.
4. `core` and `interface`:
   1. `bucket`: the bucket a duration in milliseconds falls in;
   2. `timed`: reads the caller's clock, calls the thunk, reads the clock again, and returns
      `{:latency/value v :latency/span s}`. The span is the fields given (`:span/name`, optionally
      `:span/parent` and `:span/attributes`) with the start, end, milliseconds and bucket. A thunk that
      throws leaves no span;
   3. `summary`: from a call span and the spans inside it, the call's milliseconds and bucket, each part
      name's milliseconds and share, the largest part (the first to appear among equals), and the call's
      attributes. The totals come from one pass over the spans.
5. Registration: the root `:dev` and `:test` paths, and the `agent-environments` project, which is how CI
   tests the component until a default project uses it. It is not an opt-in brick.

## Design Notes

1. The clock is a function argument, not a dependency the component reaches for. A caller passes its
   controller's clock, and tests pass a fake that advances only when the code under test pauses, so span
   times in tests are exact.
2. No emitting. Where spans go (an event stream, receipts, a log) is the caller's port. The judge will send
   them through its controller's `emit!`, so tests read them as they read receipts.
3. Parts are summed by span name, so three observation spans show as one part with their total. A part's
   share is of the call's own time; the shares need not add to 1, since time outside every span counts in
   the call only.
4. The open bucket is a separate key rather than a last bucket without an edge. Every bucket's edge is then
   required, which the map schema checks, instead of a custom check that only the last one lacks it.

## Next adopters

Not instrumented here; each would time its own calls on its own clock:

1. the LLM policy judge in `semantic-analyzer` (`judge/analyze-file-batched`): a span per judge call and a
   summary per file, to show whether batching or the model's latency dominates;
2. gate runs (`gate/check-gates`): a span per gate in the chain and a summary per chain, to find the gate
   that moves a check from flow to attention;
3. agent sessions (`agent.core/invoke`, through its retries): a span per attempt, to tell model time from
   retry and tool time.

## Testing Plan

1. `interface_test`:
   1. each edge: 0 and 99 ms instant, 100 and 999 ms flow, 1000 and 9999 ms attention, 10000 and 99999 ms
      waiting, 100000 ms and `Long/MAX_VALUE` away;
   2. `timed` reads the clock, calls the thunk, then reads the clock; the span keeps the fields given, has
      the start, end, 250 ms and `:latency/flow`, and is a valid `Span`. A thunk that throws throws, with no
      span;
   3. `summary` of an 11.5 s call with three observations, three checks and two pauses: each part's total
      and share, `:latency/waiting`, the pause largest, the attributes kept, a valid `Summary`. Equal parts
      give the first to appear, also with 20 of them, past the size where a map keeps insertion order, in
      either order; no parts give no largest; a 0 ms call gives shares of 0.0; a call without
      attributes gives none.
2. `config_test`: the shipped buckets and their edges. Refused, naming the failing key: edges out of order,
   equal edges, an edge of 0, a bucket without an edge, a bucket with an unknown key, an unqualified bucket
   name, no buckets, buckets as a map, no `:latency/beyond`, and an unknown top-level key. No config at all
   is refused; a good config is returned as given. With the caller's `*print-length*` and `*print-level*`
   at 0, the message still names the failing key. With bad shipped buckets, `timed` throws before its work
   runs.
3. Mutations, one at a time in one JVM, each reverted byte-identical: 23 mutants, each caught. They make an
   edge inclusive, drop the name beyond the edges, reverse a span's duration, read the clock after the thunk,
   read the buckets after the thunk, pick the last of equal parts or the smallest part as the largest, break
   ties in map order, divide by a 0 ms call, drop the call's attributes, bucket a span by its start or a
   summary by a fixed name, accept equal edges, an edge of 0, a bucket with an unknown key, no buckets or an
   unknown top-level key, skip the config check, keep the caller's print length or print level, bucket every
   duration as 0 ms, keep only each part's last span, and total every part as 0. Binding `*print-meta*` to
   false has no mutant: the errors carry no metadata, so no test can tell it apart.
4. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. No brick uses the component yet.

## Related Issues/PRs

Issue #2511; the readiness judge's latency work stacked on #2775 adopts it first.

## Checklist

- [x] Buckets as config with a schema, failing fast naming the key
- [x] `bucket`, `timed` and `summary`, with no state, clock or emitting of their own
- [x] Edge tests and mutations
- [ ] CI green, Copilot threads resolved, squash-merged
