;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.record-guard
  "The caller, not the read worker, owns exclusion through synchronous launch."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.attached-directory :as attached]
            [ai.miniforge.file-durability.boundary.qualified-root :as qualified]
            [ai.miniforge.file-durability.boundary.record-call :as call]
            [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.boundary.record-lock :as lock]
            [ai.miniforge.file-durability.boundary.record-lock-binding :as binding]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-layout :as layout]
            [babashka.fs :as fs])
  (:import [java.nio.channels FileChannel]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-owner! [path observed]
  (file/protected! (fs/file path))
  (binding/require-match! path observed)
  (when-not (and (identity/matches? observed path) (lock/owns-file? path observed))
    (boundary/refuse-directory! path)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-lock! [id path action exchange!]
  (file/protected! (fs/file path))
  (let [observed (identity/read-identity path)]
    (with-open [^FileChannel channel (lock/open-launch! path)]
      (if-let [held (.tryLock channel)]
        (with-open [_held ^java.lang.AutoCloseable held]
          (verify-owner! path observed)
          (action path observed exchange!))
        (boundary/launch-failure id :busy)))))

(defn- ^{:stratum 1} observe! [root id prepare! handoff! path observed exchange!]
  (anomaly/let-ok [reply (call/snapshot! exchange! id)
                   _root (qualified/resolve-root root)]
    (if (= :observed (:record/status reply))
      (anomaly/let-ok [_owner (verify-owner! path observed)
                       start! (prepare! reply)
                       _live (qualified/resolve-root root)]
        (verify-owner! path observed)
        (handoff! start!))
      (boundary/unverified-locks path))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} guard! [root id budget prepare! handoff!]
  (anomaly/let-ok [directory (qualified/resolve-root root)
                   runs (attached/check! (fs/file directory) (fs/file directory layout/records-directory))]
    (let [path (fs/path runs (str id layout/lock-suffix))
          read! (partial observe! root id prepare! handoff!)]
      (call/with-ready! root budget (partial with-lock! id path read!)))))

(comment layout/lock-suffix)
