;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.verification-artifact-reference
  "The immutable artifact links in a successful verification report.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kinds
  {:verification/published-policy :policy
   :verification/verdict :verification
   :verification/measurements :verification-measurements
   :verification/environment :verification-environment})

(defn ^{:stratum 0} kind [record]
  (get-in record [:artifact/metadata :opsv/material-kind]))

(defn ^{:stratum 0} pin [record]
  {:artifact/id (:artifact/id record)
   :content/hash (get-in record [:artifact/metadata :content/hash])})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} links [by-kind]
  (into {} (keep (fn [[field material]]
                   (when-let [record (get by-kind material)]
                     [field (pin record)])))
        kinds))

(comment (links {}))
