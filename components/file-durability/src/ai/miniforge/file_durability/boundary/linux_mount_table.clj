;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.linux-mount-table
  "Read kernel pseudo-files without FileInputStream.available/FIONREAD."
  (:require [babashka.fs :as fs])
  (:import [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} mount-table
  "Use the calling process's mount namespace rather than a host-wide table."
  "/proc/self/mountinfo")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read! [] (Files/readString (fs/path mount-table)))

(comment mount-table)
