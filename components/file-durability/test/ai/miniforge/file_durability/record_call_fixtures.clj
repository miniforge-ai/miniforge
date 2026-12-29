;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-fixtures
  (:require [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.wire-text :as wire])
  (:import [java.io ByteArrayInputStream]
           [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} budget
  "Small records, finite cold-runtime startup, and independently bounded cleanup."
  {:record/limit-bytes 64
   :record/timeout-ms 35000
   :record/exit-timeout-ms 5000})

(defn ^{:stratum 0} input [text]
  (ByteArrayInputStream. (.getBytes ^String text StandardCharsets/UTF_8)))

(defn ^{:stratum 0} observe-queue! [expected-id waiting await! turn]
  (when (= expected-id (:id turn)) (deliver waiting true))
  (await! turn))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} await-signal [signal]
  (let [{:record/keys [timeout-ms exit-timeout-ms]} budget]
    (deref signal (+ timeout-ms exit-timeout-ms) ::timeout)))

(defn ^{:stratum 1} response-input [overrides]
  (input (str (wire/encode (merge (reply/snapshot :observed record/original) overrides)) "\n")))

(comment (response-input {}))
