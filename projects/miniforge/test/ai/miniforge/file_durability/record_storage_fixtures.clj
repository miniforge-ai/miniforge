;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-storage-fixtures
  (:require [ai.miniforge.file-durability.record-layout :as paths]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} record-file [root]
  (fs/path root paths/records-directory fixture/id paths/record-name))

(defn ^{:stratum 0} lock-file
  ([root] (lock-file root fixture/id))
  ([root id] (fs/path root paths/records-directory (str id paths/lock-suffix))))

(comment (record-file "."))
