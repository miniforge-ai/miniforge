;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-lock
  "One operation per worker process prevents another descriptor releasing its POSIX lock."
  (:require [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-reply :as reply])
  (:import [java.io File]
           [java.nio.channels FileChannel]
           [java.nio.file LinkOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} options
  #{StandardOpenOption/CREATE StandardOpenOption/READ StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call! [id operation]
  (let [^File target (layout/lock-file id)]
    ;; Reject existing special files before opening; read/write also avoids a FIFO wait on substitution.
    (when-not (file/absent? target) (file/protected! target))
    (with-open [channel (FileChannel/open (.toPath target) options file/private-file-attributes)]
      (file/protected! target)
      (if-let [held (.tryLock channel)]
        (with-open [_held ^java.lang.AutoCloseable held] (operation))
        (reply/snapshot :busy nil)))))

(comment options)
