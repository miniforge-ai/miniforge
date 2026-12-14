;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-memory
  "Publication storage in memory, for tests and fake-backed runs."
  (:require [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} create
  "Storage with no records. It copies each record in and out, since a
   byte array can be changed by whoever holds it."
  []
  (let [records (atom {})]
    (reify storage/PublicationStorage
      (create-record! [_ id record]
        (let [copy (aclone ^bytes record)
              [before] (swap-vals! records #(if (contains? % id) % (assoc % id copy)))]
          (if (contains? before id) :exists :created)))
      (read-record [_ id]
        (when-let [record (get @records id)]
          (aclone ^bytes record)))
      (record-ids [_] (vec (keys @records))))))

(comment
  (storage/record-ids (create)))
