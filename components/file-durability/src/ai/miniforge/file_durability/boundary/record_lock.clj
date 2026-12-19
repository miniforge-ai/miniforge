;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-lock
  "All lock owners take the entire file. Only the sender owns a guarded snapshot."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.native-probe :as probe]
            [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.boundary.record-lock-binding :as binding]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-reply :as reply]
            [clojure.java.io :as io])
  (:import [java.io File]
           [java.nio.channels FileChannel]
           [java.nio.file LinkOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} options
  #{StandardOpenOption/CREATE StandardOpenOption/READ StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS})

(def ^{:stratum 0 :private true} owner-probe
  (delay (slurp (io/resource "config/file-durability/native/launch-owner.pl"))))

(def ^{:stratum 0 :private true} verified-owner "verified\n")

(defn ^{:stratum 0} verify-snapshot! [id]
  (let [target (file/protected! (layout/lock-file id))
        path (.toPath ^File target)]
    (binding/require-match! path (identity/read-identity path))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} open-launch! [path]
  (FileChannel/open path (disj options StandardOpenOption/CREATE) (make-array FileAttribute 0)))

(defn ^{:stratum 1} owns-file? [path {:storage/keys [device-number inode]}]
  (let [argv [descriptor/executable "-f" "-e" @owner-probe "--" (str path)
              (str device-number) (str inode)]]
    (= verified-owner (probe/read-output argv nil #{0} {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [id operation perform!]
  (let [^File target (layout/lock-file id)
        path (.toPath target)]
    ;; Reject existing special files before opening; read/write also avoids a FIFO wait on substitution.
    (when-not (file/absent? target) (file/protected! target))
    (with-open [channel (FileChannel/open path options file/private-file-attributes)]
      (file/protected! target)
      (if-let [held (.tryLock channel)]
        (with-open [_held ^java.lang.AutoCloseable held]
          (let [observed (identity/read-identity path)]
            (when-not (owns-file? path observed) (boundary/refuse-directory! path))
            (binding/verify-worker! id path observed operation)
            (perform!)))
        (reply/snapshot :busy nil)))))

(comment options)
