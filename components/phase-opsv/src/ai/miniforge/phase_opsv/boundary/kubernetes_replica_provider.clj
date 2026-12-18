;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-replica-binding :as binding]
            [ai.miniforge.phase-opsv.kubernetes-effect-schema :as native]
            [ai.miniforge.phase-opsv.kubernetes-replica-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-replica-provider-schema :as schema]
            [ai.miniforge.phase-opsv.messages :as msg]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private valid-arguments? (m/validator schema/Arguments))

(defn- ^{:stratum 0} invalid []
  (anomaly/anomaly :invalid-input (msg/ts :replicas/invalid-provider) {}))

(defn- ^{:stratum 0} diagnostics []
  (effect/provider-dispatch-diagnostics (msg/ts :replicas/unconfirmed)
                                        (msg/ts :replicas/invalid-provider)
                                        (msg/ts :replicas/submission-refused)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} admit [runtime record dispatch]
  (anomaly/let-ok [_bounded (reporting/admit [runtime record])]
    (if (valid-arguments? [runtime record dispatch])
      (anomaly/let-ok [configured (settings/load-settings
                                   runtime native/Settings [:kubernetes/node-pool-label :kubernetes/max-resources])]
        (if (binding/matches? configured record) configured (invalid)))
      (invalid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} patch! [runtime record dispatch]
  (anomaly/let-ok [configured (admit runtime record dispatch)]
    (effect/call-with-provider-dispatch! dispatch
      (partial http/send! configured record #{transport/success-status} outcome/report outcome/refused)
      (diagnostics))))

(defn ^{:stratum 2} prepare-handoff
  "Prepare the trial's code-owned handoff without entering dispatch, or return a preflight refusal."
  [runtime record dispatch]
  (anomaly/let-ok [configured (admit runtime record dispatch)]
    (partial handoff/call! configured record dispatch
             #(outcome/report record (http/observe! configured % #{transport/success-status}))
             (diagnostics))))

(comment ::required-trusted-dispatch-no-default-admission-or-experiment-activation)
