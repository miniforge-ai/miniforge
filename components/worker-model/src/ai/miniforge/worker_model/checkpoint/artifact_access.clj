;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.artifact-access
  "Read immutable material through the accepted artifact read boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface.accepted :as artifact]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint :as checkpoint]
            [ai.miniforge.worker-model.checkpoint.proof :as proof]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Ports
  [:map {:closed true}
   [:authorize! fn?]
   [:read-accepted-checkpoint! fn?]
   [:read-artifact-acceptance! fn?]])

(defn- ^{:stratum 0} refused []
  (binding/refused :unauthorized :anomalies.worker-model/checkpoint-material-mismatch))

(defn- ^{:stratum 0} request [acting source id]
  {:artifact/id id :candidate/scope {:tenant/id (:worker/tenant-id source) :run/id (:worker/run-id source)}
   :access/reader-id (:acting/principal-id acting) :access/reader-tenant-id (:acting/tenant-id acting)})

(defn- ^{:stratum 0} same-receipt? [checkpoint-proof artifact-proof]
  (let [k [:proof/receipt-id :proof/run-id :proof/sha256 :proof/decision]]
    (= (select-keys checkpoint-proof k) (select-keys artifact-proof k))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} require-accepted! [read-accepted-checkpoint! candidate]
  (anomaly/let-ok [retained (read-accepted-checkpoint! (:checkpoint/source candidate))]
    (if (and (= candidate (:checkpoint/candidate retained)) (proof/matching candidate (:checkpoint/acceptance retained)))
      retained (refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read!
  "Read one immutable artifact from the exact retained checkpoint approval.
   Trusted ports use the checkpoint acceptance store and independent application
   proof reader; the artifact boundary rechecks current authorization and labels.
   Return its accepted artifact record and digest only when the receipt is the
   checkpoint's own independently accepted receipt."
  [target {:keys [authorize! read-accepted-checkpoint! read-artifact-acceptance!] :as ports} acting candidate id]
  (let [source (:checkpoint/source candidate) digest (get-in candidate [:checkpoint/artifacts id])]
    (if (and (m/validate Ports ports) (m/validate tenancy/ActingContext acting)
             (m/validate checkpoint/Checkpoint candidate) (uuid? id) digest
             (= (:acting/tenant-id acting) (:worker/tenant-id source)))
      (anomaly/let-ok [retained (require-accepted! read-accepted-checkpoint! candidate)
                       read-proof! (fn [artifact-binding]
                                     (anomaly/let-ok [current (require-accepted! read-accepted-checkpoint! candidate)
                                                      answer (read-artifact-acceptance! candidate artifact-binding)]
                                       (if (and (= retained current)
                                                (same-receipt? (:checkpoint/acceptance retained) (:acceptance/proof answer)))
                                         answer (refused))))
                       read (artifact/read! target {:authorize! authorize! :read-acceptance! read-proof!}
                                            (request acting source id))]
        (if (= digest (:accepted/candidate-hash read)) read (refused)))
      (refused))))
