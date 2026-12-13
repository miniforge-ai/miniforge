<!--
  Title: Miniforge.ai
  Author: Christopher Lester
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment): refuse expired claims and unavailable grant lookups

## Overview

Follow-up to #2838 for #2511. The controller checks request expiry again after provider preflight,
before accessing the ledger, and again in each compare-and-set attempt after it reads the entry.
This covers new claims, duplicate requests and the claim a reconciliation makes after it settles a
stale entry. An exception from the grant authority becomes a receipted refusal without leaking the
exception message. Interrupts and fatal errors propagate.

## Layer

Environment admission and lifecycle.

## Changes in Detail

1. `controller/claim!` refuses an expired request as `request-expired` before it reads the ledger.
   Each attempt of the compare-and-set reads the clock after it reads the entry. `claimed` reserves
   nothing for a request expired at that time, and `decided` returns `request-expired` for it. The
   decision returned is the one made by the attempt whose result was kept, so a slow read or a lost
   race cannot reserve or return an environment for an expired request.
2. `lifecycle/support/live-grant` turns an exception from `:current-grant` into `grant-unavailable`.
   It rethrows an Error, and rethrows an interrupt with the thread's interrupt flag set. An
   interrupt is an InterruptedException, ClosedByInterruptException or
   FileLockInterruptionException, or a subclass of any of them, matched by class name through
   the superclass chain, or an InterruptedIOException of that exact class. Subclasses of
   InterruptedIOException, such as SocketTimeoutException, report timeouts and become refusals.
3. `fake` gains `:fake/probe-fn`, called during the probe, so a test can move the clock there.
4. `controller/withdrawal-steps` (from #2858) had its docstring after the argument vector, where it
   was an unused value. It now comes first.
5. `authority-refusal`, `after-denial` and `withdrawn?` (from #2858) move from `lifecycle/support`
   to a new `lifecycle/grant-check` namespace, in their own commit, unchanged but for docstrings.
   Their stratum metadata put them in support's layer 1, though they call one another and
   support's layer-1 fns. Once support was edited, stratum-lint's autofix spread it over five
   layers, which SL003 refuses (at most three).

## Testing

1. `clojure -M:poly test brick:agent-environment`, which also runs agent-worker, passed: 231 tests, 1000 assertions, 0
  failures, 0 errors.
2. `namespace_key_test`: a request that expires during provider preflight is refused before the
   ledger, for a new claim and for a replay of a provisioned one. An authority that throws gives
   `grant-unavailable`; an AssertionError propagates; each interrupt class, and a subclass of each
   file-channel class, is rethrown with the flag set; a SocketTimeoutException is a refusal.
3. `claim_test/test-a-claim-judges-expiry-at-each-read-of-the-entry`: a ledger read that outlasts
   the request, and a lost write race after which the request has expired, both give
   `request-expired` and leave the ledger as the rival left it.
4. `reconcile_test/test-a-request-that-expires-while-its-stale-reservation-settles-reserves-nothing`:
   the clock passes the request's expiry while reconciliation observes the stale reservation. The
   reservation is released and nothing is reserved or provisioned.
5. Mutants, each run against the named tests:
   1. `claimed` reserves without the expiry check: killed by `claim_test`.
   2. `decided` returns the decision without the expiry check: killed by `claim_test`.
   3. One clock reading per claim instead of one per attempt: killed by `claim_test`. It survives
      `reconcile_test`, whose second claim reads the clock afresh when it starts.
   4. The expiry guard moved out of `claim!` to `acquire!`, before its first claim: killed by
      `reconcile_test`. It survives `namespace_key_test`, which is why the reconcile test exists.
   5. InterruptedIOException matched through the superclass chain: killed by `namespace_key_test`
      (a socket timeout would propagate).
   6. InterruptedIOException not matched: killed by `namespace_key_test`.
   7. Interrupt classes matched by exact class only: killed by `namespace_key_test` (the
      subclasses would be refused).
   8. The interrupt flag not set before rethrowing: killed by `namespace_key_test`.

## Known Limits

1. An attempt that reads the clock before its write lands can still reserve for a request that
   expires during the write. Its environment is expired from the start, so every call except
   artifacts, cancel and release is refused, and release deletes it.
2. Since #2858, exec, copy, export and judge withdraw a namespace key when the grant is definitely
   denied. Nothing rechecks an idle keyed environment between calls; #2912 tracks that.
