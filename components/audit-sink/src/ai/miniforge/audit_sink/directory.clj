;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.directory
  "An entry store in a directory on local disk, its entries kept as
   `directory.files` writes and reads them."
  (:require
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.audit-sink.directory.files :as files]
   [ai.miniforge.audit-sink.store :as store]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} valid-directory?
  [dir]
  (or (instance? File dir)
      (and (string? dir) (not (str/blank? dir)))))

(defrecord ^{:stratum 0} DirectoryEntries [dir]
  store/EntryStore
  (entry-text [_ sequence] (files/read-entry dir sequence))
  (store-new! [_ sequence text] (files/write-entry! dir sequence text)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create
  "An entry store in `dir`, a non-blank path or a File, made on the first
   write; invalid input otherwise."
  [dir]
  (if (valid-directory? dir)
    (->DirectoryEntries (.getAbsoluteFile (io/file dir)))
    (anomalies/invalid-directory dir)))

(comment
  (store/store-new! (create "/tmp/audit-sink-repl") 1 "{}"))
