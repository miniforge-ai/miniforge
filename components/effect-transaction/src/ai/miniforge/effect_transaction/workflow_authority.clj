;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.workflow-authority
  "Check live proposal, grant and authority at claim and again at dispatch."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.envelope-signature :as envelope]
            [ai.miniforge.effect-transaction.store :as store]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} pinned? [{:keys [runtime-custody]}]
  ;; The default file factory cannot supply the controller's retained adapter.
  (and (some? runtime-custody) (identical? runtime-custody (signing/runtime-custody))))

(defn ^{:stratum 0} with-current! [{:keys [grant-directory issued-id]} operation]
  (grant/with-admission! grant-directory [issued-id]
    (fn []
      (anomaly/let-ok [current (grant/confirmed-issuance! grant-directory issued-id)]
        (operation current)))))

(defn- ^{:stratum 0} verified [controller owner]
  (let [{:keys [identity]} (identity/load-admission controller (:workflow/id owner))]
    (when (and identity (= (:workflow/identity-digest owner) (:identity/digest identity)))
      (:identity/claims identity))))

(defn- ^{:stratum 0} matches? [t current issued-id]
  (and (= issued-id (:effect/grant-id t) (:grant/id current))
       (= (:effect/class t) (:grant/effect-class current))
       (= (assoc (:effect/proposal t) :effect/id (:effect/id t)) (:grant/scope current))
       (nil? (:grant/parent-id current)) (false? (:grant/delegable? current))
       (true? (grant/check-signature current))
       (true? (envelope/check-binding t))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} live?
  [{:keys [owner controller issued-id authorize? clock stopped?]} dir t current]
  (let [claims (verified controller owner)]
    (and claims (pinned? controller) (matches? t current issued-id)
         (true? (authorize? claims current t))
         (= t (store/read-record dir (:effect/id t)))
         (grant/authorized?
          (grant/authorize current {:effect/scope (assoc (:effect/proposal t) :effect/id (:effect/id t))
                                    :usage/count 1}
                           (clock)))
         (false? @stopped?))))

(comment ::live-workflow-authority)
