;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-layout
  "Fixed relative names; constructing these paths performs no filesystem effects."
  (:require [clojure.java.io :as io])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} root (File. "."))

(def ^{:stratum 0} records-directory
  "This fixed namespace keeps run authority apart from individual grant records."
  "runs")

(def ^{:stratum 0} record-name
  "Only this leaf is authoritative; temporary siblings never count as admission."
  "authority.edn")

(def ^{:stratum 0} lock-suffix
  "Lock inodes remain beside reserved UUID directories across record replacement."
  ".lock")

(def ^{:stratum 0} lock-identity-suffix
  "Append to the lock path for its create-only device and inode receipt."
  ".identity")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} runs (io/file root records-directory))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record-file [id] (io/file runs id record-name))

(defn ^{:stratum 2} lock-file [id] (io/file runs (str id lock-suffix)))

(comment (record-file "00000000-0000-0000-0000-000000000000"))
