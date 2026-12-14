;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication
  "Synchronous immutable artifact publication, separate from mutable store caches."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-boundary :as boundary :refer [failure]]
            [ai.miniforge.artifact.publication-identity :as identity]
            [ai.miniforge.artifact.publication-read :as publication-read]
            [ai.miniforge.artifact.publication-record :as record]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stored-outcome
  "`:created` or `:exists` when the storage's answer says so, else nil."
  [answer]
  (#{:created :exists} (if (anomaly/anomaly? answer)
                         (get-in answer [:anomaly/data :publication/stored])
                         answer)))

(defn- ^{:stratum 0} confirm-content
  "`artifact`, when what is stored under its id has the same content."
  [storage artifact]
  (let [id (:artifact/id artifact)
        actual (publication-read/read-record storage id)]
    (cond
      (anomaly/anomaly? actual) actual
      (nil? actual) (failure :fault :publication/read-failed id)
      (identity/same-content? artifact actual) artifact
      :else (failure :conflict :publication/id-conflict id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish-encoded!
  "`artifact`, once `record`, its encoding, is stored and reads back."
  [storage artifact record]
  (let [id (:artifact/id artifact)
        answer (storage/create-record! storage id record)
        stored? (some? (stored-outcome answer))
        failed? (anomaly/anomaly? answer)]
    (cond
      (and stored? failed?) (boundary/retain-cleanup-failure :publication/confirmed-artifact
                                                             (confirm-content storage artifact) answer)
      stored? (confirm-content storage artifact)
      failed? answer
      :else (failure :unavailable :publication/unconfirmed id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish! [storage artifact]
  (let [id (:artifact/id artifact)
        encoded (boundary/call-with-exception-handling id :invalid-input :publication/not-portable
                                                       #(record/encode artifact))]
    (cond
      (anomaly/anomaly? encoded) encoded
      (nil? encoded) (failure :invalid-input :publication/not-portable id)
      :else (publish-encoded! storage artifact encoded))))
