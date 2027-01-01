;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-start-provider
  "API surface class 1: conditional forward gate release after unchanged owned-worker reconstruction."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-start :as start]
            [ai.miniforge.phase-opsv.boundary.kubernetes-owned-load-provider :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.kubernetes-load-start-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-load-start-provider-schema :as schema]
            [ai.miniforge.phase-opsv.messages :as msg]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} valid-arguments? (m/validator schema/Arguments))

(defn- ^{:stratum 0} diagnostics []
  (effect/provider-dispatch-diagnostics (msg/ts :load/start-unconfirmed) (msg/ts :load/invalid-start-provider)
                                        (msg/ts :load/start-submission-refused)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} configured! [runtime record dispatch read-defaults!]
  (anomaly/let-ok [configured (admission/admit runtime record dispatch valid-arguments? :load/invalid-start-provider read-defaults!)
                   _canonical (admission/reconstruct! runtime record start/prepare! :load/start-request-refused)]
    configured))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare-handoff [runtime record dispatch]
  (anomaly/let-ok [configured (configured! runtime record dispatch settings/defaults!)]
    (partial handoff/call! configured record dispatch
             #(outcome/report record (http/observe! configured % #{transport/success-status}))
             (diagnostics))))

(defn ^{:stratum 2} submit! [send! runtime record dispatch]
  (anomaly/let-ok [configured (configured! runtime record dispatch settings/safe-defaults)]
    (send! dispatch configured record #{transport/success-status}
           outcome/report outcome/refused (diagnostics))))

(comment ::exact-provider-admission)
