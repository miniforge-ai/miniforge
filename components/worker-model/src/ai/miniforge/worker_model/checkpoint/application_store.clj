;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.application-store
  "Retain one independent verdict for the exact candidate and policy revision."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.ledger-store.interface.protocol :as store]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint.application-material :as material]
            [ai.miniforge.worker-model.checkpoint.application-proof :as proof]
            [ai.miniforge.worker-model.control-ledger :as control]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} key-for [{:checkpoint/keys [source] :as candidate} revision]
  [:worker-model/checkpoint-application (:worker/tenant-id source) (:worker/run-id source)
   (:worker/task-id source) (:worker/attempt source) (hash/content-hash candidate) revision])

(defn- ^{:stratum 0} refused []
  (binding/refused :conflict :anomalies.worker-model/checkpoint-application-conflict))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read! [ledger policy-revision candidate]
  (anomaly/let-ok [{:ledger/keys [entry revision] :as row} (store/read-entry ledger (key-for candidate policy-revision))]
    (cond
      (= store/absent row) nil
      (and (= 1 revision) (map? entry)
           (= entry (proof/record candidate policy-revision (:application/verdict entry)))) entry
      :else (refused))))

(defn- ^{:stratum 1} evaluate! [{:keys [assert! policy-revision] :as options} candidate]
  (anomaly/let-ok [records (material/read! options candidate)
                   _ (material/authorize-checkpoint! options candidate)
                   _ (material/reauthorize! options (:checkpoint/source candidate) records)
                   verdict (assert! {:checkpoint/candidate candidate :checkpoint/artifact-records records})
                   current (material/read! options candidate)
                   _ (material/authorize-checkpoint! options candidate)
                   _ (material/reauthorize! options (:checkpoint/source candidate) current)]
    (if (= records current)
      (or (proof/record candidate policy-revision verdict) (refused))
      (refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decide! [ledger {:keys [policy-revision] :as options} candidate]
  (let [key (key-for candidate policy-revision)
        existing (read! ledger policy-revision candidate)]
    (cond
      (nil? existing) (anomaly/let-ok [receipt (evaluate! options candidate)
                                       _ (store/write-entry! ledger key nil receipt)
                                       current (read! ledger policy-revision candidate)]
                        (if (= receipt current) current (refused)))
      (= :anomalies.worker-model/checkpoint-application-conflict (anomaly/subtype existing)) existing
      (anomaly/anomaly? existing)
      (anomaly/let-ok [receipt (evaluate! options candidate)
                       recovered (control/resume-unconfirmed-create! ledger key receipt)]
        (if recovered
          (anomaly/let-ok [current (read! ledger policy-revision candidate)]
            (if (= receipt current) current (refused)))
          existing))
      :else existing)))
