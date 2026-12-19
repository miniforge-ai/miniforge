;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-authority-native-fixtures
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.run-authority-fixtures :as values]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [clojure.test :refer [is]])
  (:import [java.nio.file Path]))

;------------------------------------------------------------------------------ Layer 0

;; Full stop can perform two native round trips, including their cleanup.
(def ^{:stratum 0} parallel-call-wait-ms 15000)

(defn ^{:stratum 0} directory [root]
  (.toFile ^Path (durability/resolve-qualified-root root)))

(defn ^{:stratum 0} lose-write-reply [operate! root request budget]
  (let [reply (operate! root request budget)]
    (if (= :written (:record/status reply)) (values/io-failure) reply)))

(defn- ^{:stratum 0} with-handle! [f directory]
  (let [root (qualification/qualify! directory)]
    (when (is (not (anomaly/anomaly? root)) (pr-str root))
      (f root))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call-with-root [f]
  (qualification/with-lifetimes! (partial support/with-root (partial with-handle! f))))

(defn ^{:stratum 1} state-file [root id] (values/state-file (directory root) id))

(comment (call-with-root (fn [_] nil)))
