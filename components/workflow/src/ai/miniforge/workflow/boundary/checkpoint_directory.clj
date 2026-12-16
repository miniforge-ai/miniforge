;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.boundary.checkpoint-directory
  "Adapt protected storage failures to the checkpoint I/O boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.messages :as messages]
            [babashka.fs :as fs])
  (:import [java.io IOException]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} populated? [directory]
  (boolean (and (fs/directory? directory) (seq (fs/list-dir directory)))))

(defn- ^{:stratum 0} checkpoint-path [directory result]
  (if (anomaly/anomaly? result)
    (let [unsafe? (= :anomalies.file-durability/unsafe-directory (anomaly/subtype result))
          path (get-in result [:anomaly/data :durability/path] (str directory))
          message-key (if unsafe? :checkpoint/unsafe-directory :checkpoint/directory-io-failed)]
      (throw (IOException. ^String (messages/system message-key {:path path}))))
    result))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} existing! [directory]
  (checkpoint-path directory (durability/resolve-protected-directory (fs/file directory))))

(defn ^{:stratum 1} prepare! [directory]
  (checkpoint-path directory (durability/prepare-protected-directory! (fs/file directory))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exact-existing!
  "Require the named directory itself, not an alias for another lock domain."
  [directory]
  (let [expected (fs/path directory)
        actual (existing! expected)]
    (if (= expected actual)
      actual
      (throw (IOException. ^String (messages/system :checkpoint/unsafe-directory
                                                    {:path (str expected)}))))))

(comment ::checkpoint-directory-boundary)
