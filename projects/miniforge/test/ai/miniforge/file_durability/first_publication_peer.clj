;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.first-publication-peer
  "Pause a real first writer after it verifies the lock but before it creates the receipt."
  (:require [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.boundary.record-lock-binding :as binding]
            [ai.miniforge.file-durability.boundary.record-operation :as operation]
            [ai.miniforge.file-durability.boundary.record-protocol :as protocol]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-worker-process :as worker]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.file FileAlreadyExistsException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} compete! [write! target bytes replace?]
  (when (= target (binding/receipt-file (layout/lock-file fixture/id)))
    (protocol/ready!)
    (when-not (= (int \1) (.read System/in)) (throw (AssertionError.))))
  (write! target bytes replace?))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main [& _]
  (let [request (assoc (fixture/request :reserve) :record/bytes fixture/original)]
    (try+
      (with-redefs [file/write! (partial compete! file/write!)]
        (protocol/emit! (operation/perform! request worker/limit-bytes)))
      (catch FileAlreadyExistsException _ (protocol/emit! :receipt/conflict))
      (finally (shutdown-agents)))))

(comment ::test-only-first-publisher)
