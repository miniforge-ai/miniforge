;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-lock
  "Order short local grant-store admissions with persisted revocation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.store-path :as path]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.java.io :as io])
  (:import [java.io File]
           [java.nio.channels FileChannel]
           [java.nio.file FileAlreadyExistsException Files LinkOption OpenOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0 :private true} held-paths (atom #{}))

(defn- ^{:stratum 0} unavailable []
  (anomaly/anomaly :fault (msg/t :store/read-failed) {}))

(defn- ^{:stratum 0} busy []
  (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy (msg/t :store/read-failed) {}))

(defn- ^{:stratum 0} close! [^FileChannel channel] (.close channel))

(defn- ^{:stratum 0} try-lock [^FileChannel channel]
  (try (.tryLock channel)
       (catch Exception _ nil)))

(defn- ^{:stratum 0} same-lock? [^File file expected]
  (and (path/safe? file)
       (Files/isRegularFile (.toPath file) path/no-follow-options)
       (= expected (path/file-identity file false))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lock-key [^File file id create?]
  (try
    (if (path/safe? file)
      (let [parent (.getParentFile file)]
        (when create? (io/make-parents file))
        [id (or (path/file-identity parent true) (.getCanonicalPath parent))])
      (unavailable))
    (catch Exception _ (unavailable))))

(defn- ^{:stratum 1} create-lock-file! [^File file]
  (try
    (Files/createFile (.toPath file) (make-array FileAttribute 0))
    (catch FileAlreadyExistsException _ nil)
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

(defn- ^{:stratum 1} call-current! [file mode expected thunk]
  (anomaly/let-ok [_ (when (and mode (not (same-lock? file expected))) (unavailable))]
    (let [result (thunk expected)]
      (if (and (= mode :verify-publication) (not (same-lock? file expected)))
        (unavailable)
        result))))

(defn- ^{:stratum 1} admit! [channel sync! invoke!]
  (if (try-lock channel)
    (anomaly/let-ok [_ (when sync! (sync!))] (invoke!))
    (busy)))

(defn- ^{:stratum 1} with-channel! [channel operation]
  ;; Closing the channel releases the lock. Preserve callback failures and
  ;; capture the return separately because finish! discards both results.
  (let [result (volatile! nil)]
    (cleanup/finish! #(vreset! result (operation)) (partial close! channel))
    @result))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call!
  ([dir id create? mode thunk]
   (call! dir id create? mode (true? mode) thunk))
  ([dir id create? mode sync? thunk]
   (let [file (path/admission-lock dir id)]
     (anomaly/let-ok [k (lock-key file id create?)]
       (let [[before _] (swap-vals! held-paths conj k)]
         (if (contains? before k)
           (busy)
           (try
             (anomaly/let-ok [_ (when (and mode create?) (create-lock-file! file))
                              expected (when mode (path/file-identity file false))
                              _ (when (and (true? mode) (nil? expected)) (unavailable))
                              channel (open-channel file (and create? (not mode)))]
               (let [synchronize! (when (and sync? create?) (partial sync-lock! channel file))
                     invoke! (partial call-current! file mode expected thunk)]
                 (with-channel! channel (partial admit! channel synchronize! invoke!))))
             (finally (swap! held-paths disj k)))))))))

(comment (call! nil nil false false identity))
