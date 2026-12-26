<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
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
6. A refusal the judge's own re-check returns between snapshots is receipted refused, as the
   same refusal is before the call starts. `refusal/as-refusal` marks it and
   `refusal/result-outcome` honors the mark. Before, `grant-unavailable` and `ledger-unavailable`
   (type `:unavailable`) were receipted refused on the first check and failed on a retry.
7. A grant lookup that throws between judge snapshots (an interrupt or an Error) no longer reads
   as a provider throw. The judge reads the grant through `grant-check/caught-lookup`, which
   returns what `live-grant` throws as a `grant-unavailable` refusal carrying the throw.
   `leased` clears the admission, receipts the call refused, then throws it on with
   `grant-check/rethrown-after!`. If settling or the receipt sink throws, that failure is
   attached to the lookup's throwable as suppressed, unless it is that same throwable; with no
   lookup throwable, it propagates as before. Before, `support/answered` marked the lookup's throw as a call that may
   still be
   running, so the admission stayed open though no provider call was running.
8. Only the lookup is captured. A throw elsewhere in the re-check, such as the clock read after
   the lookup answered, goes on as any throw from the call does: `support/answered` receipts it
   as a provider throw, not as an unreadable authority.
9. With `:spans!`, the judge times the whole call as a span that closes after the call returns.
   If closing it fails, from its clock read or the span sink, after the call returned a lookup
   throwable, `judge/span-closed` returns the call's value and attaches the failure to that
   throwable as suppressed (`grant-check/suppress!`). `leased` then settles as in item 7. Before,
   the failure left the call as a provider throw: the lookup throwable was lost, and the
   admission stayed open as a call that may still run. Any other failure to close goes on as
   before; #2946 tracks keeping span failures out of every call's outcome.
10. `live-grant` sets the interrupt flag when it throws an interrupt on, but anything that runs
    before `leased` throws that interrupt, such as the span's clock read, may consume the flag.
    `caught-lookup` now records whether the lookup left the flag set, and `rethrown-after!` sets
    it again before it throws the lookup's throwable on.

## Testing

1. `clojure -M:poly test brick:agent-environment`, which also runs agent-worker, passed: 235 tests, 1020 assertions, 0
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
   9. `result-outcome` ignoring the refusal mark: killed by `judge_test`.
   10. The judge's re-check returning its refusal unmarked: killed by `judge_test`.
   11. The retry lookup catching only `ExceptionInfo`: killed by `judge_test`.
   12. `leased` not throwing the lookup's throw on: killed by `judge_test`.
   13. `lookup-thrown` not carrying the throw: killed by `judge_test`.
   14. `rethrown-after!` letting a settling failure replace the lookup's throwable: killed by `judge_test`.
   15. The settling failure dropped instead of suppressed: killed by `judge_test`.
   16. A settling failure swallowed when no lookup threw: killed by `judge_test`.
   17. The capture widened back to the whole authority check: killed by `judge_test`.
   18. `caught-lookup` without its catch: killed by `judge_test`.
   19. `rethrown-after!` suppressing a throwable into itself: killed by `judge_test`.
   20. `span-closed` throwing the close failure on despite a lookup throwable: killed by `judge_test`.
   21. `span-closed` dropping the close failure instead of suppressing it: killed by `judge_test`.
   Mutants 14, 15, 16 and 19 were run again on the code as it stands after item 9: all killed.
   22. `rethrown-after!` not setting the flag again: killed by `judge_test`.
   23. `caught-lookup` recording the flag as never set: killed by `judge_test`.
   24. `caught-lookup` recording the flag as always set: killed by `judge_test`.
6. `judge_test/test-a-retrys-grant-lookup-that-fails-settles-the-judge-as-refused`: the retry's
   lookup throws a RuntimeException (receipted refused as `grant-unavailable`), an
   InterruptedException or an AssertionError (receipted refused, then the same throwable reaches
   the caller, with the interrupt flag set for the interrupt). Nothing is left in flight.
7. `judge_test/test-a-retrys-lookup-throwable-outlives-a-failed-receipt`: the same lookups with a
   receipt sink that throws. An interrupt or Error reaches the caller with the sink's failure as
   its only suppressed exception, or with none when the sink throws that same Error again; a
   RuntimeException, which `live-grant` turns into a refusal, leaves the sink's failure to reach
   the caller.
8. `judge_test/test-a-throw-after-the-retrys-lookup-answered-is-not-an-authority-outage`: the
   clock read just after the retry's lookup answered throws. The call ends as `provider-threw`,
   receipted failed and kept in flight, as any throw from a call is.
9. `judge_test/test-a-retrys-lookup-throwable-outlives-a-call-span-that-fails-to-close`: with
   `:spans!`, the retry's lookup throws an interrupt or an Error, and the clock read that closes
   the call span throws after consuming any interrupt. The call is receipted refused with
   nothing in flight, and the caller gets the lookup's throwable with the clock's failure as its
   only suppressed exception, and the interrupt flag set for the interrupt and clear for the Error.

## Known Limits

1. An attempt that reads the clock before its write lands can still reserve for a request that
   expires during the write. Its environment is expired from the start, so every call except
   artifacts, cancel and release is refused, and release deletes it.
2. Since #2858, exec, copy, export and judge withdraw a namespace key when the grant is definitely
   denied. Nothing rechecks an idle keyed environment between calls; #2912 tracks that.
3. When a call fails and the ledger then refuses the write that clears its admission, the
   receipt records the call's failure but not the failed clear, for every operation
   (`support/uncleared`). The admission stays open, so a later cancel reports its drain
   uncertain. That is the cautious direction: uncertain never claims a stop. A judge whose
   retry's lookup throws now takes this path too; before, its admission stayed open as a call
   that may still run. #2938 tracks receipting the unconfirmed clear.
4. With `:spans!`, a span that fails to close (its clock read or its sink) still replaces the
   judge's value with a provider throw and keeps the admission open, unless the call returned a
   lookup throwable (Changes in Detail item 9). #2946 tracks keeping telemetry failures out of
   every call's outcome.
