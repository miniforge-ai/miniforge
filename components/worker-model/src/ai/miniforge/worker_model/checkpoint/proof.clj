;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint.proof
  "Bind an independently verified acceptance receipt to its checkpoint."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Digest [:re #"\A[0-9a-f]{64}\z"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matching [candidate proof]
  (let [run-id (get-in candidate [:checkpoint/source :worker/run-id])]
    (when (and (uuid? (:proof/receipt-id proof))
               (m/validate Digest (:proof/sha256 proof))
               (= :approve (:proof/decision proof))
               (= run-id (:proof/run-id proof) (get-in candidate [:checkpoint/workflow :workflow/id]))
               (= (hash/content-hash candidate) (:proof/candidate-hash proof)))
      (select-keys proof [:proof/receipt-id :proof/sha256 :proof/candidate-hash :proof/run-id :proof/decision]))))
