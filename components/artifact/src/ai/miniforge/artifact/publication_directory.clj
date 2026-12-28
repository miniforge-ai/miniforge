;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-directory
  "Publication storage in an existing local directory: one create-only file
   for each record."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-boundary :as boundary :refer [failure]]
            [ai.miniforge.artifact.publication-files :as files]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io File]
           [java.nio.file FileAlreadyExistsException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} safe? [directory]
  (boundary/safe-path-with-exception-handling files/safe-directory? directory))

(defn- ^{:stratum 0} link! [file temporary]
  (try (files/publish-link! file temporary)
       :created
       (catch FileAlreadyExistsException _ :exists)))

(defn- ^{:stratum 0} confirmed
  "`outcome`, once the record in `file` is durable."
  [id file outcome]
  (cond
    (not (files/regular? file)) (failure :fault :publication/read-failed id)
    (anomaly/anomaly? (files/confirm! file)) (failure :unavailable :publication/unconfirmed id)
    :else outcome))

(defn- ^{:stratum 0} record-file? [^File file]
  (str/ends-with? (.getName file) files/record-suffix))

(defn- ^{:stratum 0} filename-id [^File file]
  (let [filename (.getName file)
        prefix (subs filename 0 (- (count filename) (count files/record-suffix)))
        id (parse-uuid prefix)]
    (when (= prefix (str id)) id)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} canonical? [directory]
  (and (string? directory)
       (= directory (.getAbsolutePath (io/file directory)))
       (safe? directory)))

(defn- ^{:stratum 1} create! [directory id record]
  (if (safe? directory)
    (let [file (files/target directory id)
          temporary (files/temporary (io/file directory))]
      (boundary/store-with-cleanup id
                                   #(if (anomaly/anomaly? (files/write! temporary record))
                                      (failure :unavailable :publication/unconfirmed id)
                                      (confirmed id file (link! file temporary)))
                                   #(files/delete-temporary! temporary)))
    (failure :invalid-input :publication/unsafe-path id)))

(defn- ^{:stratum 1} read-file [directory id]
  (let [file (files/target directory id)]
    (cond
      (not (safe? directory)) (failure :invalid-input :publication/unsafe-path id)
      (files/absent? file) nil
      :else (or (when (files/regular? file) (files/read-bytes file))
                (failure :fault :publication/read-failed id)))))

(defn- ^{:stratum 1} file-ids [directory]
  (let [entries (when (safe? directory) (.listFiles (io/file directory)))
        ids (map filename-id (filter record-file? entries))]
    (if (and entries (every? some? ids))
      (vec ids)
      (failure :fault :publication/read-failed nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} over-directory
  "Storage in `directory`. A path that is not safe to publish to is refused
   by each operation."
  [directory]
  (reify storage/PublicationStorage
    (create-record! [_ id record]
      (boundary/call-with-exception-handling id #(create! directory id record)))
    (read-record [_ id]
      (boundary/call-with-exception-handling id :fault :publication/read-failed
                                             #(read-file directory id)))
    (record-ids [_]
      (boundary/call-with-exception-handling nil :fault :publication/read-failed
                                             #(file-ids directory)))))

(comment
  (storage/record-ids (over-directory "/tmp")))
