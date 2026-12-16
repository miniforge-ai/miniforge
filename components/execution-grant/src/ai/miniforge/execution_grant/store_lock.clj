;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-lock
  "Order short local grant-store admissions with persisted revocation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.store-path :as path]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.java.io :as io])
  (:import [java.io File]
           [java.nio.channels FileChannel]
           [java.nio.file LinkOption OpenOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0 :private true} held-paths (atom #{}))

(defn- ^{:stratum 0} unavailable []
  (anomaly/anomaly :fault (msg/t :store/read-failed) {}))

(defn- ^{:stratum 0} busy []
  (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy (msg/t :store/read-failed) {}))

(defn- ^{:stratum 0} try-lock [^FileChannel channel]
  (try (.tryLock channel)
       (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lock-key [^File file id create?]
  (try
    (if (path/safe? file)
      (let [parent (.getParentFile file)]
        (when create? (io/make-parents file))
        [id (or (path/file-identity parent true) (.getCanonicalPath parent))])
      (unavailable))
    (catch Exception _ (unavailable))))

(defn- ^{:stratum 1} open-channel [^File file create?]
  (try
    (let [options (cond-> [StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS]
                    create? (conj StandardOpenOption/CREATE))]
      (FileChannel/open (.toPath file) (into-array OpenOption options)))
    (catch Exception _ (unavailable))))

(defn- ^{:stratum 1} sync-lock! [^FileChannel channel ^File file]
  (try
    (.force channel true)
    (durability/sync-ancestry! (.getParentFile file))
    (catch Exception _ (unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call!
  [dir id create? durable? thunk]
  (let [file (path/admission-lock dir id)]
    (anomaly/let-ok [k (lock-key file id create?)]
      (let [[before _] (swap-vals! held-paths conj k)]
        (if (contains? before k)
          (busy)
          (try
            (let [before-open (path/file-identity file false)]
              (anomaly/let-ok [opened (open-channel file create?)]
                (with-open [^FileChannel channel opened]
                  (if (try-lock channel)
                    (anomaly/let-ok [_ (when durable? (sync-lock! channel file))]
                      (let [held (path/file-identity file false)]
                        (if (and before-open (not= before-open held))
                          (unavailable)
                          (thunk held))))
                    (busy)))))
            (finally (swap! held-paths disj k))))))))

(comment (call! nil nil false false identity))
