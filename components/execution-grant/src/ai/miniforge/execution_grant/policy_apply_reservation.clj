;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.policy-apply-reservation
  "Classify N10 permanent apply without granting permission to execute it.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} effect-class
  "Distinct class for permanent policy apply and separately granted rollback."
  :effect/policy-apply)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} required? [class scope]
  (or (= effect-class class)
      (and (map? scope) (contains? scope :opsv/policy-apply))))

(comment (required? effect-class {}))
