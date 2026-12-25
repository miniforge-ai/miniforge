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
      without padding and aligned at three offsets). `redactor` pairs each form of the value with the same form of
      the token. The token's base64 forms come from `base64-source`, the longest prefix of the token's bytes whose
      length is congruent to the value's modulo 3. Each replacement then ends in a partial group of the size of
      the form it replaces, with the same padding, so an echo inside a longer base64 string still decodes. With
      the whole token, a value whose length is a multiple of 3 took the token's padded form, ending in `==`, and an
      unpadded whole form that matched inside a longer string shifted the rest of it by one character. It refuses
      a value shorter than 16 bytes, blank or nil included, with `{:refusal :value-too-short}`: a blank value has no
      forms, and an empty pattern matches at every position, so the gateway must not start with it. `redact`
      replaces every form in a text, matched exactly, for bodies and header values.
      It and `redact-name` read the redactor's keys by lookup, not `:keys` destructuring: clj-kondo 2026.10.20 checks a
      destructured argument against each map `redactor` can return, its refusal included.
      `redact-name` matches the same forms without regard to ASCII case, for header names: HTTP/2 lowercases field
      names, so a name can carry a form lowercased. Forms that differ only in case, such as hex lower and upper,
      share one name key, with the first form's token replacement. The relay redacts only whole bodies and whole
      server-sent events (§5.8.7 item 4), so no form is split across the text it redacts and no hold-back is needed.
      An earlier commit in this PR had a streaming hold-back, `step`; the last redaction commit removes it, since
      whole-event relaying leaves it without a caller.
   2. `request`: `check` accepts a route that declares `:local`, such as Claude Code's credential-less
      `HEAD /api/hello`, before any other check; the gateway answers it itself. For every other request it
      refuses, in order, anything but the exact client-header token or a non-blank other
      auth header (`credential-not-issued`), an undeclared method and path (`path-not-allowed`), and `Upgrade`
      (`upgrade-refused`). The token comparison is constant-time. `upstream-headers` removes hop-by-hop and
      §5.4's headers and every auth header, then adds the credential header. `route-label` names a request's
      route for evidence: the matched declared route, or `unmatched-route` / `unmatched-method`, never the
      client's own method or path (§5.8.10).
   3. `response`: `plan` streams only an uncoded response whose media type is exactly `text/event-stream` and buffers
      every other one, because http-kit cannot abort a body once its headers are out. A Content-Type that holds a comma
      is buffered, since a repeated field or a list in one names more than one media type. It refuses `206`, `101` and a
      coding other than gzip or deflate, a list of codings included. A repeated field is read whole, so
      `Content-Encoding` twice is a list and a second `Connection` value's names are dropped. `relayed-headers` removes
      hop-by-hop, framing, coding, cookie and digest headers and redacts the rest: names with `redact-name`, values with
      `redact`. The hop-by-hop set includes `Proxy-Authenticate` and `Proxy-Authentication-Info`, which apply only to
      the next client on the chain (RFC 9110 §11.7.1, §11.7.3). A header whose redacted name is not a field-name (RFC
      9110 §5.1) is dropped. With `base64-source` a redacted name gains no padding, so this drops names that already
      were not field-names. The server library in babashka 1.13.231, the image's, answers a response whose header name
      is not a token with its own `500`, whose body repeats the name; the one in babashka 1.12.217 writes the name
      unchecked.
   4. `interface/program-files`: the classpath files of the gateway program. A test checks that each is on the
      classpath and requires only the others or namespaces babashka bundles. The OCI executor copies these
      files into the sidecar in a later PR.
2. `deps.edn`, `projects/miniforge/deps.edn`: register the component; `bb.edn`'s `miniforge` task lists its
   source directory, as `bb-miniforge-classpath-test` requires of every project brick.
3. `tasks/test_runner.clj`, `tests/graalvm_compatibility_test.clj`: `bb test:graalvm` also runs the gateway's
   tests under babashka, which is the runtime the sidecar uses. CI runs that task under the pinned babashka and
   under bb.edn's minimum. The paths it adds to the classpath are `graalvm-test-paths`, which
   `graalvm-task-test` reads for its expected classpath.
4. `specs/normative/N11-delta-2-egress-control.md`, after a merge of main brings in §5.8:
   1. §5.8.7 item 2: a header whose redacted name is not a field-name is removed.
   2. §5.8.8: the base64 forms of the replacement come from the token prefix above, and an echo embedded in a
      longer base64 string keeps up to 2 bytes of the value at each end, a property of base64 alignment.
   3. §5.8.7 item 3: a response whose Content-Type holds a comma is buffered.

### Size

MINIFORGE_PR_BUDGET_OVERRIDE: 606 reportable lines, 6 over. The PR stood at 596 when Copilot found that a repeated
Content-Type was streamed; the fix and its regression cases add 10. Moving them to a later PR would leave this PR's
`plan` streaming an ambiguous response, and no docstring was cut to fit.

## Testing Plan

1. The four test namespaces pass under babashka 1.12.217 and on the JVM.
2. Redaction: every form replaced by the token's form; a base64 echo with 0 to 3 leading bytes, decoded after
   redaction, no longer holds the value's middle; hex in both cases; a nil, blank, 8-byte or 15-byte value gets
   no redactor and a 16-byte one does. A base64 echo inside a longer string decodes after redaction, keeps the
   text after the value and no longer holds the value, over 120 cases: values of 108, 111, 112 and 113 bytes, 0
   to 2 bytes before, no byte or one of `\n`, space, `"` and `t` after, padded and unpadded. Before the
   `base64-source` change, 98 of them decoded. Two mutants, the whole token as the base64 source and the wrong
   sign in the prefix length, are each caught. The split-across-chunks case moves to the
   server PR's relay tests, where the chunks are.
3. Requests: Test Obligations 27 and 28, the header list of obligation 29, the `:local` cases of obligation 44
   (no credential needed for the probe, an upstream route without a token refused, no exemption without
   `:local`), and the evidence names of obligation 41, a token-valued path and method included.
4. Responses: the stream and buffer plan, the refusals, and header filtering with a value in a header name
   and value. A lowercased raw value and a lowercased base64 form in a header name are redacted; a header value
   and a body are still matched exactly, so a lowercased value there is left as it is. A repeated
   `Content-Encoding` (`gzip` twice, `identity` then `gzip`, `gzip` then `br`) is refused, a second `Connection`
   value's name is dropped, and `text/event-stream+json` is buffered. `Proxy-Authenticate` and
   `Proxy-Authentication-Info` are not relayed. A name that holds the base64 of a 54-byte value keeps a redacted
   name that is a field-name, and upstream names holding `/` or `=` are dropped. A repeated Content-Type and a list
   in one field, each with `text/event-stream` and a parameter first, are buffered. Six mutants (each proxy field
   left in, the name check removed, `=` or `/` allowed in a name, the comma check removed) are each caught.

## Deployment Plan

No runtime change: nothing loads the component yet. Later PRs in the stack add its callers:

1. #3330 adds the server entrypoint, `ai.miniforge.model-gateway.main`, which the gateway sidecar runs under
   babashka.
2. The executor's gateway acquire PR (`feat/oci-gateway-acquire`, opened after #3376) adds the first JVM caller.
   dag-executor's `gateway-acquire` requires `model-gateway.interface` for the program files the sidecar mounts.
   Until it lands, `poly check` prints warning 207, which reports model-gateway as unused in the miniforge project.
   The project lists the component so that `poly test` runs its tests.

## Related Issues/PRs

1. N11-delta-2 §5.8 spec PR (docs/n11-delta-model-gateway).
2. #3265 — runs the agent CLI in the capsule; the gateway supplies its credential.
3. #3329, the relay, and #3330, the server, stacked on this PR.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Tests run under babashka and the JVM
- [ ] Every Copilot finding fixed or answered
