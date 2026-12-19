;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.application-material
  "Inspect authorized immutable candidate material for the independent assertion."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.worker-model.binding :as binding]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (binding/refused :unauthorized :anomalies.worker-model/checkpoint-material-mismatch))

(defn- ^{:stratum 0} request [acting source id]
  {:artifact/id id
   :candidate/scope {:tenant/id (:worker/tenant-id source) :run/id (:worker/run-id source)}
   :access/reader-id (:acting/principal-id acting)
   :access/reader-tenant-id (:acting/tenant-id acting)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authorize-checkpoint! [{:keys [authorize-checkpoint! acting policy-revision]} candidate]
  (anomaly/let-ok [current (authorize-checkpoint! acting candidate)]
    (when-not (= policy-revision current) (refused))))

(defn- ^{:stratum 1} inspect! [{:keys [artifact-target authorize! source-owned? acting policy-revision]} source id digest]
  (let [request (request acting source id)]
    (anomaly/let-ok [owned? (source-owned? source id digest)
                     _ (when-not (true? owned?) (refused))
                     permit (authorize! request)
                     _ (when-not (and (= request (:access/request permit))
                                      (= policy-revision (:access/policy-revision permit))) (refused))
                     record (artifact/inspect-candidate artifact-target
                                                       (merge (select-keys request [:artifact/id :candidate/scope])
                                                              (select-keys permit [:access/at :access/allowed-labels])))
                     actual (artifact/content-digest record)]
      (if (= digest actual)
        (anomaly/let-ok [confirmed (artifact/publish! artifact-target record)]
          (if (= record confirmed) confirmed (refused)))
        (refused)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [{:keys [read-checkpoint!] :as options} candidate]
  (anomaly/let-ok [reference (read-checkpoint! (:checkpoint/workflow candidate))]
    (if (= reference (:checkpoint/workflow candidate))
      (reduce-kv (fn [records id digest]
                   (let [record (inspect! options (:checkpoint/source candidate) id digest)]
                     (if (anomaly/anomaly? record) (reduced record) (assoc records id record))))
                 {} (:checkpoint/artifacts candidate))
      (refused))))
