;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.application-material
  "Inspect authorized immutable candidate material for the independent assertion."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.worker-model.binding :as binding]
            [clojure.set :as set])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (binding/refused :unauthorized :anomalies.worker-model/checkpoint-material-mismatch))

(defn- ^{:stratum 0} request [acting source id]
  {:artifact/id id
   :candidate/scope {:tenant/id (:worker/tenant-id source) :run/id (:worker/run-id source)}
   :access/reader-id (:acting/principal-id acting)
   :access/reader-tenant-id (:acting/tenant-id acting)})

(defn- ^{:stratum 0} valid-permit? [request revision permit]
  (and (= request (:access/request permit)) (= revision (:access/policy-revision permit))
       (instance? Instant (:access/at permit)) (set? (:access/allowed-labels permit))
       (every? keyword? (:access/allowed-labels permit))))

(defn- ^{:stratum 0} permitted-material? [permit record]
  (let [{:candidate/keys [labels retain-until]} (:artifact/content record)]
    (and (set/subset? labels (:access/allowed-labels permit))
         (.isBefore ^Instant (:access/at permit) ^Instant retain-until))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authorize-checkpoint! [{:keys [authorize-checkpoint! acting policy-revision]} candidate]
  (anomaly/let-ok [current (authorize-checkpoint! acting candidate)]
    (when-not (= policy-revision current) (refused))))

(defn- ^{:stratum 1} inspect! [{:keys [artifact-target authorize! source-owned? acting policy-revision]} source id digest]
  (let [request (request acting source id)]
    (anomaly/let-ok [owned? (source-owned? source id digest)
                     _ (when-not (true? owned?) (refused))
                     permit (authorize! request)
                     _ (when-not (valid-permit? request policy-revision permit) (refused))
                     record (artifact/inspect-candidate artifact-target
                                                        (merge (select-keys request [:artifact/id :candidate/scope])
                                                               (select-keys permit [:access/at :access/allowed-labels])))
                     actual (artifact/content-digest record)]
      (if (= digest actual)
        (anomaly/let-ok [confirmed (artifact/publish! artifact-target record)
                         current (authorize! request)]
          (if (and (= record confirmed) (valid-permit? request policy-revision current)
                   (not (.isBefore ^Instant (:access/at current) ^Instant (:access/at permit)))
                   (permitted-material? current confirmed))
            confirmed (refused)))
        (refused)))))

(defn ^{:stratum 1} reauthorize! [{:keys [authorize! acting policy-revision]} source records]
  (reduce-kv (fn [_ id record]
               (let [request (request acting source id)
                     permit (authorize! request)]
                 (cond
                   (anomaly/anomaly? permit) (reduced permit)
                   (and (valid-permit? request policy-revision permit) (permitted-material? permit record)) nil
                   :else (reduced (refused)))))
             nil records))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [{:keys [read-checkpoint!] :as options} candidate]
  (anomaly/let-ok [reference (read-checkpoint! (:checkpoint/workflow candidate))]
    (if (= reference (:checkpoint/workflow candidate))
      (reduce-kv (fn [records id digest]
                   (let [record (inspect! options (:checkpoint/source candidate) id digest)]
                     (if (anomaly/anomaly? record) (reduced record) (assoc records id record))))
                 {} (:checkpoint/artifacts candidate))
      (refused))))
