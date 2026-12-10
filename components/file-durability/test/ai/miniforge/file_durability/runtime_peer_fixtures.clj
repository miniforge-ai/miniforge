;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.runtime-peer-fixtures
  "Select installed peer runtimes without assuming JVM and Babashka classpaths match."
  (:require [ai.miniforge.file-durability.boundary.lock-protocol :as protocol]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [babashka.fs :as fs])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private peer-classpath-property
  "Use the installed peer classpath rather than assuming the JVM and BB layouts match."
  "miniforge.test.lock-peer-classpath")

(def ^{:stratum 0} limits
  "Native fixtures allow cold peer startup; deployments supply their own EDN bounds."
  {:lock/timeout-ms 20000
   :lock/poll-interval-ms 15
   :lock/exit-timeout-ms 5000})

(defn- ^{:stratum 0} peer-executable []
  (case (protocol/runtime-kind)
    :jvm (fs/which "bb")
    :babashka (fs/which "java")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} peer-config [classpath]
  (let [path (peer-executable)]
    (when path
      {:peer/executable (.getAbsoluteFile ^File (fs/file path))
       :peer/classpath classpath})))

(defn ^{:stratum 1} peer-classpath []
  (some-> (or (System/getProperty peer-classpath-property)
              (when (= :jvm (protocol/runtime-kind)) (System/getProperty "java.class.path")))
          runtime/absolute-classpath))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} require-peer! []
  (or (some-> (peer-classpath) peer-config)
      (throw (ex-info "Native storage fixtures require the other installed runtime." {}))))

(comment (peer-classpath))
