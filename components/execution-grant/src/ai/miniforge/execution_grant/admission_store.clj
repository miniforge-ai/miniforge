;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.admission-store
  "Identify the shared authority root before taking a model ownership lock."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.store-codec :as codec]
            [ai.miniforge.execution-grant.store-lock :as lock]
            [ai.miniforge.execution-grant.store-publication :as publication]
            [ai.miniforge.execution-grant.store-read :as reader]
            [clojure.java.io :as io])
  (:import [java.io File]
           [java.nio.file Files LinkOption]
           [java.nio.file.attribute BasicFileAttributes]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} marker [dir]
  (io/file dir "grants" ".admission-store.edn"))

(defn- ^{:stratum 0} failure []
  (anomaly/anomaly :unavailable (msg/t :store/read-failed) {}))

(defn- ^{:stratum 0} file-identity [^File marker]
  (try
    (let [^BasicFileAttributes attributes (Files/readAttributes
                                           (.toPath marker) BasicFileAttributes
                                           (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))]
      (some-> (.fileKey attributes) str))
    (catch Exception _ nil)))

(defonce ^{:stratum 0 :private true} local-process (random-uuid))

(defn ^{:stratum 0} recovery-allowed?
  "Call under the existing ownership lock. A different lock domain needs
   trusted operator evidence that the previous owner cannot run."
  [store previous effect-id]
  (let [verify! (:store/verify-owner-gone! store)
        domain (:store/lock-domain previous)]
    (and (uuid? domain)
         (string? (:store/marker-file previous))
         (or (= previous (select-keys store [:store/marker-file :store/lock-domain]))
             (and verify!
                  (true? (verify! {:effect/id effect-id :store/id (:store/id store)
                                   :previous-backend previous
                                   :current-backend (select-keys store [:store/marker-file :store/lock-domain])})))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} effect-directory [{:store/keys [directory]}]
  (when directory
    (str (io/file (.getParentFile ^File (marker directory)) "model-effects"))))

(defn- ^{:stratum 1} lock-domain []
  ;; Linux exposes a kernel boot ID shared by processes on the same node.
  ;; On other platforms prove recovery ownership only within this process.
  (try
    (java.util.UUID/fromString (.trim ^String (slurp "/proc/sys/kernel/random/boot_id")))
    (catch Exception _ local-process)))

(defn- ^{:stratum 1} read-store [marker]
  (reader/read-record marker :store/kind :model-authority
                      [:map {:closed true} [:store/kind [:= :model-authority]] [:store/id :uuid]]
                      failure))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} known-id [dir]
  (anomaly/let-ok [stored (read-store (marker dir))]
    (:store/id stored)))

(defn ^{:stratum 2} open! [dir]
  (let [absolute (str (.normalize (.toPath (.getAbsoluteFile (io/file dir)))))
        file (marker absolute)
        candidate {:store/kind :model-authority :store/id (random-uuid)}]
    (anomaly/let-ok [current (or (read-store file)
                                 (publication/publish-with-exception-handling!
                                  file (codec/wire-text candidate) candidate failure #(or (read-store file) (failure))))
                     confirmed (publication/confirm! file current failure)]
      (assoc confirmed :store/directory absolute :store/marker-file (file-identity file)
                       :store/lock-domain (lock-domain)))))

(defn ^{:stratum 2} with-owner! [{:store/keys [directory id marker-file]} effect-id create? run!]
  (let [file (when directory (marker directory))
        same? #(and file (uuid? id) (string? marker-file)
                    (= marker-file (file-identity file))
                    (= id (:store/id (read-store file))))]
    (if (same?)
      (lock/call! directory id effect-id create? create? #(if (same?) (run!) (failure)))
      (failure))))

(comment (open! nil))
