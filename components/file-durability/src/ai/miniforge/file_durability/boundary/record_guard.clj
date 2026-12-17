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
            [babashka.fs :as fs]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.channels FileChannel]))

;------------------------------------------------------------------------------ Layer 0

;; Different record paths can alias one inode. Closing even a losing second
;; descriptor would release this process's POSIX lock on the first launch.
(defonce ^{:stratum 0 :private true} launching? (atom false))

(defn- ^{:stratum 0} with-slot! [path action]
  (file/protected! (fs/file path))
  (let [observed (identity/read-identity path)]
    (with-open [^FileChannel channel (lock/open-launch! path)]
      (if-let [held (lock/try-launch! channel)]
        (with-open [_held ^java.lang.AutoCloseable held]
          (binding/require-match! path observed)
          (action path observed))
        (boundary/unverified-locks path)))))

(defn- ^{:stratum 0} observe! [root request budget accept! path observed]
  (anomaly/let-ok [reply (call/operate! root request budget)
                   _root (qualified/resolve-root root)]
    (file/protected! (fs/file path))
    (binding/require-match! path observed)
    (if (and (= :observed (:record/status reply))
             (lock/owns-launch? path observed)
             (identity/matches? observed path))
      (accept! reply)
      (boundary/unverified-locks path))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-owner! [id action]
  (if (compare-and-set! launching? false true)
    (try+ (action) (finally (reset! launching? false)))
    (boundary/unverified-locks id)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} guard! [root id budget accept!]
  (anomaly/let-ok [directory (qualified/resolve-root root)
                   runs (attached/check! (fs/file directory) (fs/file directory layout/records-directory))]
    (let [path (fs/path runs (str id layout/lock-suffix))
          request {:record/id id :record/operation :read}
          read! (partial observe! root request budget accept!)]
      (with-owner! id (partial with-slot! path read!)))))

(comment (deref launching?))
