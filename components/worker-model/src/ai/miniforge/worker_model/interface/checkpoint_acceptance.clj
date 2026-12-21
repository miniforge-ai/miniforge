;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.interface.checkpoint-acceptance
  "API surface class 1. Trusted storage of independently approved checkpoints."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint :as checkpoint]
            [ai.miniforge.worker-model.checkpoint.acceptance-store :as accepted]
            [ai.miniforge.worker-model.control-ledger :as control]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invalid []
  (binding/refused :invalid-input :anomalies.worker-model/invalid-request))

(defn- ^{:stratum 0} unavailable []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ports [ledger read-proof!]
  (let [read! (fn [source]
                (if (m/validate worker/Binding source) (accepted/read! ledger source) (invalid)))]
    {:record-accepted! (fn [candidate]
                         (if (m/validate checkpoint/Checkpoint candidate)
                           (accepted/remember! ledger read-proof! candidate)
                           (invalid)))
     :read-accepted-checkpoint! read!
     :read-accepted! (fn [source]
                       (anomaly/let-ok [record (read! source)] (:checkpoint/acceptance record)))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open!
  "Open the checkpoint acceptance store on the environment's pinned hosted
   authority. The trusted composition supplies read-proof!, a read-only
   application verifier of durable independent approval for the exact
   candidate, using the job acceptance receipt fields. Workers get no
   publication port. :record-accepted! stores one immutable candidate and
   proof per worker run/task/attempt and returns it only on acknowledged
   persistence. :read-accepted-checkpoint! returns the record for the exact
   source binding or nil; :read-accepted! is the continuation proof reader.
   Each read can return an anomaly on unavailable or contradictory history."
  [environment read-proof!]
  (if (and (m/validate env/Controller environment) (fn? read-proof!))
    (if-let [owner (env/model-authority-store environment)]
      (anomaly/let-ok [ledger (grant/with-model-store! owner (fn [_] (control/open owner)))]
        (ports ledger read-proof!))
      (unavailable))
    (invalid)))

(comment (open! nil nil))
