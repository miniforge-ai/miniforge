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

(def ^{:stratum 0} limit-reply
  "The Claude CLI's limit reply, written out: it comes from outside miniforge.
   Every matcher reads it as a rate limit."
  "You've hit your limit · resets 2pm")

(def ^{:stratum 0} missed-limit-wording
  "A limit wording that implement's and verify's matchers miss and that the
   runner's and the DAG's matchers read as a rate limit."
  "You hit your limit")

(defn ^{:stratum 0} judged-phase
  "A phase whose error carries its own rate-limit judgment, as implement
   (`implement-result/build-phase-error`) and verify (`attach-verify-error`)
   set `:rate-limited?` on the phase error."
  [message rate-limited?]
  {:error {:message message
           :rate-limited? rate-limited?}})

(comment ::rate-limit-judgment-fixtures)
