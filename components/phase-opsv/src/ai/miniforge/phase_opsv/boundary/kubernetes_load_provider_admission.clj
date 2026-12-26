;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-provider-admission
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-settings :as settings]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-effect-schema :as native]
            [ai.miniforge.phase-opsv.kubernetes-load-binding :as binding]
            [ai.miniforge.phase-opsv.kubernetes-load-provider-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-load-schema :as load-schema]
            [ai.miniforge.phase-opsv.messages :as msg]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} valid-arguments? (m/validator schema/Arguments))

(def ^{:stratum 0 :private true} valid-load?
  (m/validator [:tuple load-schema/Limits load-schema/LoadWorkerSettings]))

(defn- ^{:stratum 0} invalid []
  (anomaly/anomaly :invalid-input (msg/ts :load/invalid-provider) {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settings-for [runtime record dispatch read-defaults!]
  (anomaly/let-ok [_bounded (reporting/admit [runtime record])]
    (if (valid-arguments? [runtime record dispatch])
      (settings/load-settings runtime native/Settings [:kubernetes/node-pool-label :kubernetes/max-resources] read-defaults!)
      (invalid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit
  ([runtime record dispatch] (admit runtime record dispatch settings/safe-defaults))
  ([runtime record dispatch read-defaults!]
   (anomaly/let-ok [configured (settings-for runtime record dispatch read-defaults!)]
     (let [input (binding/input record)]
       (if (and (valid-load? [(:limits input) (:runtime input)]) (binding/matches? configured record input))
         configured
         (invalid))))))

(comment ::canonical-bounded-inert-load-only)
