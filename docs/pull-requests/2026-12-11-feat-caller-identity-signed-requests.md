<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(caller-identity): a reference adapter that checks signed requests

## Overview

This PR adds the signed reference adapter (#2508). It puts a signature check in front of the reference adapter:
each request carries its caller's HMAC-SHA256 signature of the request as the server received it, under a key the
directory holds for that caller, and a Unix timestamp. A request whose signature does not verify, or whose
timestamp is more than the configured skew from the service's clock, is refused; the directory then decides as the
reference adapter does. Loading the directory from a file that only its owner may read comes in the next PR, stacked
on this one.

## Motivation

The reference adapter trusts the caller id it is given. The HTTP base takes the identity ports as arguments, and
the deployable composition must not ship an adapter that trusts a header. Until a production identity adapter
exists, this one gives the hosted service real caller authentication for local use, tests and first deployments.

## Layer

Adapter: `caller-identity` only. Base branch: `main`. No new dependencies; HMAC and SHA-256 come from the JDK.

1. Owning brick: `caller-identity`.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `reference/request` (new): the canonical form of a signed request and its signature.
   1. One line per field, joined by a line feed: the scheme tag `miniforge-request-v1`, the method, the target (path
      and query exactly as received), the timestamp, the caller id, the principal id, the `Idempotency-Key` header,
      the `Content-Type` header, and the body's SHA-256 hex.
   2. A header is written `-` when absent and `=` then its value when present, so an empty header differs from
      none.
   3. `Request` (closed) is what the server fills in from the request it received. No field may hold CR or LF.
   4. `SigningKey`: 32 to 64 bytes as lowercase hex.
   5. `signed?` compares with `MessageDigest/isEqual`, in constant time.
2. `reference/signed` (new): the adapter.
   1. `Material` (closed): `:material/caller-id`, `:material/principal-id`, `:material/timestamp` (Unix seconds as
      sent), `:material/signature` (64 lowercase hex) and `:material/request`.
   2. Order: shape, then signature, then skew. A caller with no key is checked against a stand-in key, so it costs
      the same HMAC as a known caller, and gets the same `bad-signature` refusal, so a client cannot tell whether a
      caller id exists. `stale-request` stays distinct: it is decided only after a valid signature. Then the inner
      reference adapter decides on the caller id and principal alone.
   3. The skew comes from `config/caller-identity/signed-requests.edn`, `:max-skew-seconds`, 300 as shipped, Malli
      schema 1 to 3600. A config that does not load or validate is a fault when the adapter is built.
   4. A directory that leaves any caller without a key is `invalid-directory`, naming the callers.
3. `reference/directory`: optional `:directory/signing-keys`, a map of caller id to `SigningKey`, no two alike.
   1. Two callers holding one key could sign as each other, so that is `:signing-key/shared`, naming the callers.
      Keys are compared as HMAC uses them: it zero-pads a key to its 64-byte block, so a key and the same key
      followed by zero bytes are one key. Only defined callers are named, since an undefined holder's id may be a
      key.
   2. Keys held for callers the directory does not define are `:signing-key/undefined-callers`, counted, not named:
      a mistake can put a key where a caller id goes.
   3. Malli's explanation of a directory names entries only by schema field or UUID; any other key reads
      `:directory/entry`. Malli names a failing or unexpected entry by its map key, which can be a signing key.
   4. A key with no nonzero byte is `:signing-key/zero`: HMAC uses it as the empty key, and it is the stand-in key
      an unknown caller is checked against.
   5. `read-edn`'s refusal no longer carries the reader's message, which can quote the text the reader stopped at,
      a signing key included.
4. `interface`: `signed-reference-adapter` and `request-signature`, the signing function a client or test uses. A
   key that is not a `SigningKey` is `invalid-input`, naming no key.
5. Messages for the four new refusals.
6. `docs/architecture/job-service-api.md`: the signed adapter replaces "scheme not settled".

## Design Notes

1. What is signed. Everything the service acts on: method, target with its query, `Idempotency-Key`, `Content-Type`
   and the body. Signing the idempotency key, with absent distinct from empty, stops a captured POST from being
   sent again within the window under a new key to create a second run. Signing the content type keeps a body from
   being re-read under another type.
2. The principal id is signed in its lowercase hyphenated UUID form, whatever form the header carried; the
   timestamp and headers are signed as sent. The HTTP base refuses a principal header in any other form, so the
   header text is always the text signed.
3. Where the request fields come from. The HTTP base fills `:material/request` from the request it received; the
   caller sends only its id, the principal, the timestamp and the signature, in headers.
4. No secret leaves the adapter. A request refusal's data is `{}`, a shape refusal's too: Malli's explanation
   names an unexpected map key, which could be the signature. A directory refusal names a caller only when the
   directory defines it, names Malli's failing entries only by schema field or UUID, and quotes nothing the reader
   stopped at. The inner adapter is given only the caller id and principal. Tests search every refusal for any 16
   characters in a row of each key, in either case, and of the signature sent.
5. The directory file. This PR takes the directory as a value. The next PR loads it from a file and states the
   file's required permissions.
6. Clock. `:now` in the options replaces the system clock, for tests.

## Known Limits

1. Replay within the window. A captured request can be sent again, unchanged, within `max-skew-seconds` of its
   timestamp. Once the idempotency key is signed this is harmless for submits: the same key and body replay the run
   the first request created, and nothing new starts. A replayed read returns what the caller could already read.
   Controls are not routed yet; the controls PR must give each control request an idempotency key or a control id
   for the same reason. A nonce store would close the window; it is not part of a reference adapter.
2. Shared secrets. Both sides hold the key, so a leaked directory file lets its reader sign as any caller. Rotation
   is a file edit and a restart.
3. No deployment in the form. The canonical form names no host or deployment, so a request signed for one
   deployment verifies on another that holds the same key for that caller. Give each deployment its own keys.
4. The plain reference adapter accepts a directory that holds signing keys, and ignores them. A composition that
   builds it from a keyed directory authenticates unsigned requests. The deployable composition must choose the
   signed adapter.
5. Timing. The signature compare is constant-time by `MessageDigest/isEqual`, and an unknown caller costs the same
   HMAC; a test checks the HMAC runs, but no test measures time.

## Testing Plan

1. `request_test`: the canonical form of a submit, line by line; absent, empty and `-` headers each give a
   different line; the signature equals an HMAC computed in the test apart from the code; uppercase, truncated and
   other-key signatures, an empty one and none are not signed; a signing key that is not 32 to 64 bytes of lowercase
   hex is `invalid-input`, and the refusal holds no part of it.
2. `signed_test`:
   1. The conformance suite passes, with a key per caller.
   2. A signed submit authenticates as app-a acting for alice; a signed read with no headers and no body too; a
      principal app-a may not act for gets the reference adapter's refusal.
   3. Changing any signed field after signing is `bad-signature`: method, target, query, idempotency key (to
      another, to empty, removed), content type (changed, removed), body hash, timestamp, principal, caller id, or a
      signature made with another caller's key.
   4. Skew: 300 s either way is accepted, 301 s is `stale-request`. A bad signature on a timestamp an hour off is
      `bad-signature`, so a client learns nothing of the clock.
   5. A CR or LF in a header or caller id, a malformed timestamp or signature, a missing field or an added one is
      `invalid-input`, with empty data even when the signature is sent as an unexpected key. A caller with no key
      gets the `bad-signature` refusal, equal to a known caller's apart from its time, after one HMAC, and so does
      one that signs with the all-zero stand-in key.
   6. No refusal holds any 16 characters in a row of a key or of the signature sent.
   7. A directory with a keyless caller, a key for no caller, a key where a caller id goes (also holding a defined
      caller's key), two callers sharing a key or one that differs only by trailing zero bytes, a key with no
      nonzero byte, a malformed key, keys and caller ids swapped, a key as a caller id with a malformed value, or a
      key as an unexpected top-level entry is `invalid-directory`, holding no part of any key.
   8. With the config's skew replaced by 10 s, 10 s off is accepted and 11 s is stale, so the adapter reads the
      config rather than the default. With no clock given, a request signed at the fixtures' fixed past time is
      stale, so the default clock is the system's.
3. `directory_test`: a file the reader stops in at a signing key is `unreadable-directory`, without the key.
4. `signing_config_test`: the shipped skew is 300; left out, the default; the largest allowed is taken; 0, one past
   the largest, another key or no config map is `invalid-signing-config`, not the default; text that is not EDN is
   `unreadable-signing-config`.
5. Counts: 24 tests, 200 assertions, 0 failures across the seven caller-identity test namespaces this PR holds,
   run as the mutant runner's baseline through the shared lock.
6. Babashka: the pre-commit GraalVM check loads every component interface in babashka. It found that babashka does
   not expose `java.util.HexFormat`, so hex is converted by hand.
7. Mutants: 40 of 41 caught; the survivor is equivalent. Mutants 39 to 41 came when an unknown caller and a
   bad signature became one refusal, 42 to 44 with the fixes for Copilot's first review, and 45 to 50 with the
   fixes for the second review pass. Numbers 22 to 24 and 27 tested the directory file loader and move to the next
   PR with it. A script applies each mutant, reloads the caller-identity namespaces, runs its test namespaces in one JVM
   through the shared lock, and restores the file byte-identically
   (checked by SHA-256), after a baseline with no failures. Mutant 9 survived the first run; the test that a field
   added to the material is refused came with its fix. Files are under
   `components/caller-identity/src/ai/miniforge/caller_identity/`.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 1 | canonical: the target is left out | `reference/request.clj` | caught |
   | 2 | canonical: the idempotency key is left out | `reference/request.clj` | caught |
   | 3 | canonical: the content type is left out | `reference/request.clj` | caught |
   | 4 | canonical: the body hash is left out | `reference/request.clj` | caught |
   | 5 | canonical: the principal is left out | `reference/request.clj` | caught |
   | 6 | header-field: an absent header is written as empty | `reference/request.clj` | caught |
   | 7 | signed?: any signature is accepted | `reference/request.clj` | caught |
   | 8 | Line: a line break is accepted | `reference/request.clj` | caught |
   | 9 | Material: other keys are accepted | `reference/signed.clj` | caught |
   | 10 | verified: an unknown caller is not refused (before the two refusals became one) | `reference/signed.clj` | caught |
   | 11 | verified: a bad signature is not refused (before the two refusals became one) | `reference/signed.clj` | caught |
   | 12 | verified: a stale request is not refused | `reference/signed.clj` | caught |
   | 13 | skewed?: the skew itself is refused | `reference/signed.clj` | caught |
   | 14 | skewed?: only a future timestamp is refused | `reference/signed.clj` | caught |
   | 15 | verified: an unknown caller is checked against the first caller's key | `reference/signed.clj` | survived, equivalent: an unknown caller is refused before the HMAC result is read, so the key sets only the refusal's cost, which no test times |
   | 16 | keyless: a caller without a key is accepted | `reference/signed.clj` | caught |
   | 17 | signed-adapter: the inner adapter gets the whole material | `reference/signed.clj` | caught |
   | 18 | signed-adapter: no signature check | `reference/signed.clj` | caught |
   | 19 | Settings: a skew of 0 is accepted | `reference/signing_config.clj` | caught |
   | 20 | Settings: no upper bound | `reference/signing_config.clj` | caught |
   | 21 | settings: no default when the skew is left out | `reference/signing_config.clj` | caught |
   | 25 | reference-problems: a key for an undefined caller is accepted | `reference/directory.clj` | caught |
   | 26 | Directory: a malformed key is accepted | `reference/directory.clj` | caught |
   | 28 | signature: a key that is not a SigningKey is used anyway | `reference/request.clj` | caught |
   | 29 | validate: what Malli says of the signing keys is kept | `reference/directory.clj` | caught |
   | 30 | reference-problems: shared keys are not reported | `reference/directory.clj` | caught |
   | 31 | reference-problems: undefined callers are named | `reference/directory.clj` | caught |
   | 32 | signed-adapter: the default skew, not the config | `reference/signed.clj` | caught |
   | 33 | system-now: a fixed instant | `reference/signed.clj` | caught |
   | 39 | verified: an unknown caller gets its own subtype | `reference/signed.clj` | caught |
   | 40 | verified: only the signature is checked, not that the caller is known | `reference/signed.clj` | caught |
   | 41 | verified: neither is checked | `reference/signed.clj` | caught |
   | 42 | shared-keys: keys compared as written, not as HMAC uses them | `reference/directory.clj` | caught |
   | 43 | shared-keys: undefined holders included | `reference/directory.clj` | caught |
   | 44 | authenticate: the shape refusal carries Malli explanation | `reference/signed.clj` | caught |
   | 45 | read-edn: the reader message is kept | `reference/directory.clj` | caught |
   | 46 | redacted: only the signing keys entry is redacted | `reference/directory.clj` | caught |
   | 47 | redacted: string keys are kept | `reference/directory.clj` | caught |
   | 48 | reference-problems: an all-zero key is accepted | `reference/directory.clj` | caught |
   | 49 | verified: the skew is checked before the signature | `reference/signed.clj` | caught |
   | 50 | verified: no HMAC for an unknown caller | `reference/signed.clj` | caught |

## Size

586 reportable lines of 600, by `bb pr-budget`. Six commits, each under 200: the canonical form and signature
(199), the signing config (74), the signed adapter (188), the review fixes with this doc (69), one refusal for an
unknown caller or a bad signature with Copilot's first findings (77), and the second review pass (49).

## Deployment Plan

Nothing deploys. The deployable composition PR chooses this adapter and mounts the directory file the next PR
loads.

## Follow-ups

1. Directory file (next PR, stacked on this one): load the directory from a file that grants nothing to group or
   others, and state the file's required permissions.
2. HTTP base: bind `X-Miniforge-Caller`, `X-Miniforge-Principal`, `X-Miniforge-Timestamp` and
   `X-Miniforge-Signature`, and fill `:material/request` from the received request.
3. Example client: sign with `request-signature`'s scheme.

## Rules Review Notes

1. Validation at boundaries (004): the adapter validates `Material` once, in `authenticate`; the skew config is
   validated when the adapter is built; signing keys are validated with the directory.
2. Exceptions as data (005, 211): `signing-config/settings` catches with slingshot `try+` and answers an anomaly;
   an Error is rethrown. No other new catch.
3. Named constants (006): the scheme tag, algorithm, default and largest skew, stand-in key and config path are
   named; tests name the shipped skew.
4. No dead code (008): each new function is reached from the interface or a test of it.
5. Localization (050): the four new refusal messages are in the system catalog. No user-facing text.
6. Stratified design (210): each new file has at most three layers.
7. Documentation (600): namespace docstrings are five lines or fewer; trivial functions have none.
8. Secrets: no new code logs. Refusal data never holds a key or a signature; tests check every refusal for any part
   of each key, in either case.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.

## Checklist

- [x] Canonical form, signature, skew from config
- [x] No key or signature in any refusal
- [ ] CI green, Copilot threads resolved, squash-merged
