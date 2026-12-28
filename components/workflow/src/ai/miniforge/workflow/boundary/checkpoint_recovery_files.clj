;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.boundary.checkpoint-recovery-files
  "Read only protected, bounded records named by the committed checkpoint manifest."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-directory :as directory]
            [ai.miniforge.workflow.checkpoint-store-generation :as generation]
            [ai.miniforge.workflow.checkpoint-store-paths :as paths]
            [ai.miniforge.workflow.checkpoint-store-records :as records]
            [ai.miniforge.workflow.messages :as messages]
            [babashka.fs :as fs]
            [clojure.edn :as edn])
  (:import [java.io PushbackReader StringReader]
           [java.nio ByteBuffer]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files LinkOption OpenOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-record-bytes
  "Inclusive byte bound on each persisted record, before strict UTF-8 decoding."
  (* 16 1024 1024))

(defn ^{:stratum 0} refused [category]
  (anomaly/anomaly category (messages/t :checkpoint/recovery-source-refused) {}))

(defn ^{:stratum 0} generation-id [run-dir recorded phase]
  (when (string? recorded)
    (let [path (fs/path recorded)
          relative (when (and (fs/absolute? path) (= path (.normalize path))
                              (.startsWith path (fs/path run-dir)))
                     (mapv str (fs/components (fs/relativize run-dir path))))
          [prefix id] relative
          suffix (if phase
                   [paths/phase-checkpoints-directory-name (str (name phase) ".edn")]
                   [paths/machine-snapshot-filename])]
      (when (and (= prefix generation/generations-directory-name)
                 (re-matches #"[0-9]{13}-[0-9a-f]{8}" (or id ""))
                 (= relative (into [prefix id] suffix)))
        id))))

(defn- ^{:stratum 0} parse-record [text]
  (with-open [reader (PushbackReader. (StringReader. text))]
    (let [end (Object.)
          options {:eof end}
          record (edn/read options reader)]
      (when (and (map? record) (identical? end (edn/read options reader))
                 (= records/checkpoint-format-version (:checkpoint/format-version record)))
        [record (config/sha256-hex text)]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-record [path]
  (with-open [stream (Files/newInputStream path
                                           (into-array OpenOption [StandardOpenOption/READ LinkOption/NOFOLLOW_LINKS]))]
    (let [bytes (.readNBytes stream (inc max-record-bytes))]
      (when (<= (alength bytes) max-record-bytes)
        (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap bytes)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [path]
  (let [parent (directory/exact-existing! (fs/parent path))
        checked (fs/path parent (fs/file-name path))]
    (if (true? (durability/file-protection (fs/file checked)))
      (or (some-> checked read-record parse-record) (refused :invalid-input))
      (refused :unavailable))))

(comment (generation-id "/run" "/other/file.edn" nil))
