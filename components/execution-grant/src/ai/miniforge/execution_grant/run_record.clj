;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-record
  "Exchange only opaque run records through the retained storage capability."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.run-schema :as schema]
            [ai.miniforge.execution-grant.store-codec :as codec]
            [ai.miniforge.execution-grant.store-read :as reader]
            [ai.miniforge.file-durability.interface :as durability])
  (:import [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} budget
  "Bound individual fence records and native round trips, not the workload."
  {:record/limit-bytes (* 64 1024)
   :record/timeout-ms 5000
   :record/exit-timeout-ms 1000})

(defn ^{:stratum 0} failure [id type message-key]
  (anomaly/anomaly type (msg/t message-key) {:workflow-run/id id}))

(defn- ^{:stratum 0} request [id operation]
  {:record/id (str id) :record/operation operation})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} encode [record]
  (try
    (.encodeToString (Base64/getEncoder) (-> record codec/->wire codec/wire-text codec/strict-utf8))
    (catch Exception _ (failure (:workflow-run/id record) :fault :run/write-failed))))

(defn ^{:stratum 1} decode [id {:record/keys [content]}]
  (reader/decode-utf8-record (.decode (Base64/getDecoder) ^String content)
                             :workflow-run/id id schema/Record
                             (partial failure id :fault :run/read-failed)))

(defn- ^{:stratum 1} exchange! [root id request]
  (anomaly/let-ok [reply (durability/operate-record! root request budget)]
    (case (:record/status reply)
      (:busy :conflict) (failure id :conflict :run/id-conflict)
      :refused (failure id :fault (if (= :read (:record/operation request))
                                   :run/read-failed :run/write-failed))
      reply)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe! [root id]
  (anomaly/let-ok [reply (exchange! root id (request id :read))]
    (case (:record/status reply)
      :missing nil
      :observed (anomaly/let-ok [record (decode id reply)]
                  (assoc reply :authority/record record))
      (failure id :fault :run/read-failed))))

(defn ^{:stratum 2} reserve! [root id content]
  (exchange! root id (assoc (request id :reserve) :record/content content)))

(defn ^{:stratum 2} compare-and-write! [root id expected content]
  (exchange! root id (assoc (request id :compare-and-write)
                            :record/expected expected :record/content content)))

(comment (request (random-uuid) :read))
