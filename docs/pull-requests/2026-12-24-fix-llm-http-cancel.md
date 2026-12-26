<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): the HTTP backend stops waiting at a cancel or the deadline

## Overview

A direct HTTP backend call (an API-key provider) now stops waiting for
its reply when the run's cancel check says so. It returns a `:timeout`
anomaly with catalog text, `:http.system/run-cancelled`, and
`:reason :cancelled`.

The check is `cancellation/*cancel-requested?*`, which the llm
component already exposes. On main, `runner-iteration` binds it to the
run's stop flag. With PR #3328, a governed run's deadline sets it too,
so on its own this PR ends the wait at a stop, and with PR #3328 also
at the deadline.

## Motivation

`http-backend/http-post-request` dereffed http-kit's response with no
bound but the 600 s idle timeout, and read no cancel. A stopped run, or
one past its deadline, waited for the provider's reply, up to 600 s
after its last byte. N11 §2.2 requires a run to end by its deadline.

This change was first part of PR #3338. It is llm component code, a
lower stratum than the workflow, and needs nothing from that PR or
PR #3328, so it is its own PR off main. That also keeps PR #3338 under
the 600-line budget.

### The JDK 21 behaviour

A JDK 21 behaviour shaped the fix. A `java.net.http.HttpClient`
request timeout does not end a `send` while a body read it waits on is
blocked: `send` returns only when the read does. On JDK 21.0.6 a send
with a 1 s timeout was still waiting at 3 s, blocked on a request body
read from an `InputStream`. A client timeout alone is therefore not a
bound.

This backend uses http-kit's client, not `java.net.http`, and the
blocked read it faces is the server's reply. The fix does not rely on
any client timeout. `await-response` derefs the response one poll
interval at a time, `[:stream :poll-interval-ms]`, and reads the cancel
check between derefs. The test in the Testing Plan has the server send
the status line, the headers and 5 bytes of a 100-byte body, then hold
the connection for 30 s. The call must return at the cancel, about
300 ms in, while the body read is still blocked, not when the read
returns.

## Changes in Detail

| File | Change |
|------|--------|
| `llm/.../llm_client/http_backend.clj` | `await-response` waits for the response one poll interval at a time and returns `::cancelled` once the cancel check is true. `http-post-request` returns `cancelled-anomaly` then. |
| `llm/.../llm_client/http_wire.clj` | New `transport-error`, used by `parse-provider-response` and `parse-ollama-response`: a transport anomaly is still the `http_error` failure, and a cancelled request's anomaly (`:reason :cancelled`) is kept as its `:anomaly`. |
| `llm/resources/config/llm/messages/en-US.edn` | `:http.system/run-cancelled`. |
| `projects/miniforge/test/.../llm/http_backend_cancel_integration_test.clj` (new) | The held-body test, through `http-post-request` and through `http-complete`. |
| `llm/test/.../http_providers_test.clj`, `llm_anomaly_shape_test.clj` | Their `http/post` stubs return what the timed deref takes. |

### Review fixes

Copilot's review of 69aa1b547:

1. Thread 5055747042: the cancel was lost on the completion path. Both
   response parsers turned every transport anomaly into an
   `:unavailable` `http_error`, so `llm/chat` saw neither the `:timeout`
   nor `:reason :cancelled`. `transport-error` keeps the cancellation
   anomaly as the failed response's `:anomaly` (through `llm-error`'s
   `:failure-anomaly`, as `response-parse-error` does), with the
   `http_error` type and the catalog text. Any other transport failure
   is wrapped as before. The CLI backends already report a cancel as a
   `:timeout` with `:cancelled`.
2. Thread 5055747067: the test armed the cancel on a 300 ms timer that
   started before the server had sent anything. The cancel is now armed
   only after the server has sent its partial reply, and the test checks
   the call is still waiting then. The server is released at the end
   instead of sleeping 30 s.

Copilot's review of 504adf9eb:

1. Thread 5056337462: two `http/post` stubs did not take the timed
   deref (`deref` with a timeout, `IBlockingDeref`). The idle-timeout
   test's stub returned a `delay`, and the throwing stub implemented
   only `IDeref`. Both calls threw `ClassCastException`, which
   `http-post-request` caught as a transport failure, and the tests
   still passed because they checked only the request options or the
   anomaly's type. The idle-timeout stub now returns a delivered
   promise, as http-kit does, and the test checks the response comes
   back. The throwing stub also implements `IBlockingDeref`, and the
   test checks the anomaly carries the stub's exception message. Both
   tests are renamed `test-<behavior>`, with `given → outcome` testing
   strings, since their assertions changed.

### Known limits

1. A request the run stopped waiting for is not aborted. It runs on at
   the provider until the provider replies or the 600 s idle timeout
   passes, so the provider may still bill for it. It holds no thread
   here.
2. Its usage is not recorded in the run's cost, since nothing reads the
   late reply.

http-kit 2.9.0's client cannot abort one pending request. Its request
API returns a promise and has no cancel. Two mechanisms come close, and
neither is used:

1. A request's `:filter` (`IFilter`) can abort it by returning false,
   but http-kit asks it only when headers or body bytes arrive. A
   non-streaming completion's headers usually come only once the
   provider has finished, so the abort would come after the work is
   done.
2. `HttpClient.stop` closes every connection of a client. Using it for
   one call needs a client of its own, with its own selector thread,
   for every call.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `http-backend-cancel-integration-test` (new, under
   `projects/miniforge/test`, since it serves HTTP on a socket and waits
   for the cancel): the server holds its reply mid-body, and the run's
   cancel turns true only after the server has sent its partial reply,
   with the call still waiting. `http-post-request` must return the
   `:timeout` anomaly with the catalog text and `:reason :cancelled` in
   under 3 s. `http-complete`, for an Anthropic and an Ollama backend
   (the two response parsers), must return a failed response whose
   `:anomaly` is that `:timeout`, with `:reason :cancelled`.
2. The llm component's tests, unchanged.
3. Source mutants: `http-post-request` dereffing the response directly,
   as before; `transport-error` re-wrapping the cancellation as
   `:unavailable`, as before. The new tests must fail.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
5. The project test requires only llm src namespaces, so CI's project
   classpath has everything it loads.

Results: the llm component's 34 test namespaces and the new project
test, 364 tests and 2151 assertions, with 0 failures and 0 errors. The
new test takes 514 ms. The source mutant fails it with 5 failed
assertions. The other tests over 100 ms are on main and unchanged.

After the review fixes: `http-backend-cancel-integration-test` and
`http-providers-test` ran 38 tests and 219 assertions, with 0 failures
and 0 errors. The re-wrapping mutant failed 4 assertions, the
`:anomaly` checks for both backends. The two project tests take 257 ms
and 519 ms. The other llm namespaces were not rerun; CI runs them.

After the stub fixes: `http-providers-test` and `llm-anomaly-shape-test`
ran 41 tests and 233 assertions, with 0 failures and 0 errors. Each
mutant was caught: the idle-timeout stub back to a `delay`, 1 failed and
0 erred; the throwing stub back to `IDeref` only, 1 failed and 0 erred;
the caught exception replaced in the anomaly, 1 failed and 0 erred; a
successful response turned into an anomaly, 1 failed and 0 erred.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

## Deployment Plan

None. Without a stop or a deadline, the call waits as before.

## Related Issues/PRs

1. PR #3338: the nested-run deadlines, where this change started.
2. PR #3328: the governed run's deadline, which sets the cancel check at
   the deadline.
3. N11 §2.2: a run ends by its deadline.

## Checklist

1. [x] Apache header on the new Clojure file.
2. [x] User-facing text in the message catalog.
3. [x] Failure returned as an anomaly, not thrown.
4. [x] Slow test under `projects/miniforge/test`.
5. [ ] Results recorded above.
