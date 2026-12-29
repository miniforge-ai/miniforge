;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.rate-limit-judgment-fixtures
  "Phase errors that carry their own phase's rate-limit judgment, shared by the
   runner's and the DAG's rate-limit tests.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failing-tests-summary
  "Verify's error for one failing test named for rate limits, written out from
   its `:verify/tests-failed` and `:verify/failing-tests` messages: that
   catalog is another brick's. Verify judges it not a rate limit."
  "Tests failed: 1 failure(s), 0 error(s) Failing: rate-limit-retry-test")

(def ^{:stratum 0} limit-reply-match
  "The part of the Claude CLI's limit reply that verify's rate-limit matcher
   finds; verify sets the match as `:rate-limited?`."
  "You've hit your limit")

(def ^{:stratum 0} missed-limit-wording
  "A limit wording that implement's and verify's matchers miss and that the
   runner's and the DAG's matchers read as a rate limit."
  "You hit your limit")

(def ^{:stratum 0} timeout-reading-as-limit
  "Verify's timeout error, written out from its `:verify/timed-out` message,
   for a deadline whose digits hold 429. Verify's rate-limit matcher reads it;
   verify judges it a timeout."
  "Verify test runner timed out after 1429000ms (cmd: bb test)")

(def ^{:stratum 0} timeout-limit-match
  "What verify's rate-limit matcher finds in `timeout-reading-as-limit`: the
   deadline's digits hold 429."
  "429")

(def ^{:stratum 0} unfinished-check-reason
  "Implement's error for a linter stopped at its deadline, written out from the
   gate's `:lint/timed-out` message. Every matcher reads the linter's name as a
   rate limit."
  "The repository's rate-limit check (`bb lint:rate-limit`) did not finish within 180000 ms and was stopped.")

(defn ^{:stratum 0} judged-phase
  "A phase whose error carries its own rate-limit judgment RATE-LIMITED?, of
   the type its phase sets: implement's a boolean
   (`implement-result/build-phase-error`); verify's its matcher's match, false
   or nil (`attach-verify-error`)."
  [message rate-limited?]
  {:error {:message message
           :rate-limited? rate-limited?}})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} limit-reply
  "The Claude CLI's limit reply, written out: it comes from outside miniforge.
   Every matcher reads it as a rate limit."
  (str limit-reply-match " · resets 2pm"))

(defn ^{:stratum 1} timed-out-phase
  "Verify's phase after a timeout whose MESSAGE its rate-limit matcher also
   reads (finding MATCH): `attach-verify-error` sets both `:timeout?` and
   `:rate-limited?`."
  [message match]
  (assoc-in (judged-phase message match) [:error :timeout?] true))

(def ^{:stratum 1} unfinished-check-phase
  "Implement's phase when only a check that never finished denied it
   (`leave-implement`): the verdict is its judgment."
  (assoc (judged-phase unfinished-check-reason false) :verdict :implement/check-unfinished))

(comment ::rate-limit-judgment-fixtures)
