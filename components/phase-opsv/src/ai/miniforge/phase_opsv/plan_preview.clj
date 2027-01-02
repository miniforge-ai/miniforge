;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.plan-preview
  "Preview the registered gates with only evidence available at planning time."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.governance-evaluation :as evaluation]
            [ai.miniforge.phase-opsv.governance-schema :as schema]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.plan :as plan]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} runtime-policy [opts]
  (let [policy (:opsv/governance opts)]
    (cond
      (nil? policy) (anomaly/anomaly :invalid-input (msg/ts :governance/missing-policy) {})
      (m/validate schema/RuntimePolicy policy) policy
      :else (anomaly/anomaly :invalid-input (msg/ts :governance/invalid-policy) {}))))

(defn- ^{:stratum 0} guidance [{:keys [reason-code remediation type]}]
  ;; Raw check errors can include exception text and private policy limits.
  (if (= :check-error type)
    {:action :check-runtime-policy :reason-code type :summary (msg/ts :governance/preview-check-error)}
    (assoc (select-keys remediation [:action :summary]) :reason-code reason-code)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} status [id result]
  (assoc (evaluation/domain-result id result)
         :gate/remediation (mapv guidance (:errors result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} preview [opts input]
  (anomaly/let-ok [policy (runtime-policy opts)
                   assessment (plan/assess input)]
    (let [ids opsv/opsv-gate-ids
          pack (:opsv/experiment-pack assessment)
          evidence (select-keys assessment [:opsv/experiment-pack-hash])
          checks (evaluation/evaluate-checks ids {} pack evidence policy)]
      (assoc assessment
             :policy/revision (:policy/revision policy)
             :opsv/gate-preview (mapv status ids (:results checks))))))

(comment ::preview-has-no-envelope-and-no-verified-evidence)
