<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(model-gateway): redaction and request and response rules

## Overview

Adds the `model-gateway` component's pure layer: the redaction of a credential value's forms, the checks on a
capsule's request, and the plan and header filtering for an upstream response. These implement N11-delta-2
§5.8.5, §5.8.7 and §5.8.8. The HTTP server, upstream client and entry point that use them come in the next PR.

## Motivation

A governed capsule's agent CLI needs a model credential, and the provider key must not enter the capsule. The
operator chose a run-scoped gateway token (2026-12-24): a sidecar holds the key and the capsule holds a token.
The gateway runs under babashka in its sidecar, with only its own files on the classpath, so this layer uses
only Clojure and the JDK.

## Changes in Detail

1. `components/model-gateway`, new:
   1. `redact`: the forms §5.8.8 matches (raw, hex in both cases, base64 standard and URL-safe, whole with and
      without padding and aligned at three offsets). `redactor` pairs each form of the value with the same form
      of the token. `step` redacts a stream, holding back only a tail that could still begin a form, so a
      server-sent event that cannot hold the value goes out at once.
   2. `request`: `check` refuses, in order, anything but the exact client-header token or a non-blank other
      auth header (`credential-not-issued`), an undeclared method and path (`path-not-allowed`), and `Upgrade`
      (`upgrade-refused`). The token comparison is constant-time. `upstream-headers` removes hop-by-hop and
      §5.4's headers and every auth header, then adds the credential header.
   3. `response`: `plan` streams only an uncoded `text/event-stream` response and buffers every other one,
      because http-kit cannot abort a body once its headers are out. It refuses `206`, `101` and a coding other
      than gzip or deflate. `relayed-headers` removes framing, coding, cookie and digest headers and redacts the
      rest, names included.
   4. `interface/program-files`: the classpath files of the gateway program. A test checks that each is on the
      classpath and requires only the others or namespaces babashka bundles. The OCI executor copies these
      files into the sidecar in a later PR.
2. `deps.edn`, `projects/miniforge/deps.edn`: register the component.
3. `tasks/test_runner.clj`, `tests/graalvm_compatibility_test.clj`: `bb test:graalvm` also runs the gateway's
   tests under babashka, which is the runtime the sidecar uses. CI runs that task under the pinned babashka and
   under bb.edn's minimum.

## Testing Plan

1. The four test namespaces pass under babashka 1.12.217 and on the JVM.
2. Redaction: every form replaced by the token's form; a base64 echo with 0 to 3 leading bytes, decoded after
   redaction, no longer holds the value's middle; every form split across two chunks, at sampled positions
   including each of its first and last four bytes, redacts the same as the whole; an event that cannot begin
   a form is not held.
3. Requests: Test Obligations 27 and 28, and the header list of obligation 29.
4. Responses: the stream and buffer plan, the refusals, and header filtering with a value in a header name
   and value.

## Deployment Plan

No runtime change: nothing loads the component yet.

## Related Issues/PRs

1. N11-delta-2 §5.8 spec PR (docs/n11-delta-model-gateway).
2. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
