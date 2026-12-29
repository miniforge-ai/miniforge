;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-grant-issuer
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-context :as recovery]
            [ai.miniforge.phase-opsv.effect-authority :as authority]
            [ai.miniforge.phase-opsv.effect-registration :as registration]
            [ai.miniforge.phase-opsv.kubernetes-recovery-plan-schema :as plan]
            [ai.miniforge.phase-opsv.recovery-delivery :as delivery]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} recovery-operations (set plan/operations))

(defn- ^{:stratum 0} request [prepared]
  (let [proposal (:proposal prepared)
        keys (get-in grant/issuance-policies [:opsv/experiment :policy/scope-keys])]
    (assoc (select-keys proposal keys)
           :workflow-run/status (get-in prepared [:context :execution/status])
           :effect/class (:effect/class proposal)
           :effect/preflight {:preflight/type :preflight/opsv-staging-experiment
                              :preflight/result :allow})))

(defn- ^{:stratum 0} prepare! [current! runtime prepared issue!]
  (anomaly/let-ok [ctx (current! runtime)]
    (if (and (= (:execution/id ctx) (get-in prepared [:proposal :workflow-run/id]))
             (= (admission/snapshot ctx) (admission/snapshot (:context prepared))))
      issue!
      (admission/refused))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recovery? [prepared]
  (contains? recovery-operations (get-in prepared [:proposal :opsv/experiment :opsv/operation])))

(defn- ^{:stratum 1} issue-current! [runtime prepared now receipt]
  (anomaly/let-ok [issued (grant/issue-for-effect (:breach-directory runtime) (request prepared) now)]
    (if receipt
      (delivery/register! receipt issued #(registration/register! (dissoc runtime :control) issued now))
      (authority/abandon! runtime issued now (registration/register! runtime issued now)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} forward! [runtime prepared now]
  (if (recovery? prepared)
    (admission/refused)
    (let [issue! (partial issue-current! runtime prepared now nil)]
      (attempt/forward! (:control runtime) (partial prepare! admission/current-context! runtime prepared issue!)))))

(defn ^{:stratum 2} recovery! [runtime prepared now]
  ;; Check the retained owner, but keep recovery outside the stopped forward grant bag.
  (if (recovery? prepared)
    (delivery/receive! (:control runtime) now
                       (fn [receipt]
                         (let [issue! (partial issue-current! runtime prepared now receipt)]
                           (attempt/recovery! (:control runtime) (partial prepare! recovery/current! runtime prepared issue!)))))
    (admission/refused)))

(comment
  (request {:proposal {} :context {:execution/status :running}}))
