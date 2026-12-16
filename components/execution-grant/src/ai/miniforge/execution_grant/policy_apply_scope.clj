;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.policy-apply-scope
  "Check a typed proposal before journaling it; never decide execution authority."
  (:require [ai.miniforge.execution-grant.policy-apply-reservation :as reservation]
            [ai.miniforge.execution-grant.policy-apply-scope-schema :as schema]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} scope? (m/validator schema/Scope))

(defn- ^{:stratum 0} same-target-namespace? [scope]
  (let [{:keys [runtime/target opsv/resources]} (:opsv/policy-apply scope)]
    (every? #(= (:namespace target) (:namespace %)) resources)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} valid-proposal? [effect-class effect-id proposal]
  (and (= reservation/effect-class effect-class)
       (scope? proposal)
       (= effect-id (:effect/id proposal))
       (not= effect-id (get-in proposal [:opsv/policy-apply :rollback/original-apply-id]))
       (same-target-namespace? proposal)))

(comment ::typed-durable-intent-is-not-adopted-issuer-or-provider-authority)
