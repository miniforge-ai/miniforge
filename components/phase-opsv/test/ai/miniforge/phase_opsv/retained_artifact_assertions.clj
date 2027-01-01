;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.retained-artifact-assertions
  "Check what can be reconstructed from retained references in a full simulated run."
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase-opsv.verification-schema :as verification]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} report-links
  {:verification/published-policy :policy
   :verification/verdict :verification
   :verification/measurements :verification-measurements})

(def ^{:stratum 0} ^:private simulated-material-counts
  {[:experiment-pack :experiment-pack] 1
   [:metric-snapshot :opsv-metric-snapshot] 1
   [:convergence :review] 1
   [:policy :operational-policy-proposal] 2
   [:verification :opsv-verification-report] 1
   [:verification-measurements :opsv-metric-snapshot] 1
   [:verification-lineage :opsv-verification-report] 1
   [:actuation :review] 1})

(defn ^{:stratum 0} reopen [directory refs]
  (mapv (partial artifact/read-published directory) refs))

(defn- ^{:stratum 0} material-kind [record]
  (get-in record [:artifact/metadata :opsv/material-kind]))

(defn- ^{:stratum 0} linked-record [by-id content field]
  (get by-id (get-in content [field :artifact/id])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} assert-link [by-id content [field kind]]
  (let [stored (linked-record by-id content field)
        {id :artifact/id digest :content/hash} (get content field)]
    (is (uuid? id))
    (is (= id (:artifact/id stored)))
    (is (= kind (material-kind stored)))
    (is (string? digest))
    (is (= digest (get-in stored [:artifact/metadata :content/hash])))))

(defn- ^{:stratum 1} assert-report [by-id report]
  (let [content (:artifact/content report)
        verdict (:artifact/content (linked-record by-id content :verification/verdict))
        receipt (:artifact/content (linked-record by-id content :verification/measurements))
        policy (:artifact/content (linked-record by-id content :verification/published-policy))]
    (is (= :opsv-verification-report (:artifact/type report)))
    (is (true? (:passed? verdict)))
    (is (uuid? (:verification/id content)))
    (is (= (select-keys receipt verification/correlation-keys)
           (select-keys content verification/correlation-keys)))
    (is (= (hash/content-hash policy) (:opsv/policy-hash content)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} assert-simulated-retention [records]
  (let [by-id (into {} (map (juxt :artifact/id identity)) records)
        report (first (filter #(= :verification-lineage (material-kind %)) records))]
    (is (= (count records) (count by-id)))
    (is (= simulated-material-counts (frequencies (map (juxt material-kind :artifact/type) records))))
    (assert-report by-id report)
    (doseq [link report-links]
      (assert-link by-id (:artifact/content report) link))))

(comment (reopen "." []))
