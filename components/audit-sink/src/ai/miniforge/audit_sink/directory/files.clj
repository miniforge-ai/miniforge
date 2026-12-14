;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.directory.files
  "Entry files in a directory: one per entry, named by its sequence
   number. An entry is written whole to a temporary file beside it and
   forced to stable storage, then linked into place. The link fails when
   the entry exists, so an entry is never replaced and a reader never sees
   part of one."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.anomalies :as anomalies]
   [ai.miniforge.file-durability.interface :as durability])
  (:import
   [java.io File]
   [java.nio ByteBuffer]
   [java.nio.charset CharacterCodingException CodingErrorAction StandardCharsets]
   [java.nio.file FileAlreadyExistsException Files NoSuchFileException]))

;------------------------------------------------------------------------------ Layer 0

;; Plain try: this component has no slingshot dependency (rule 211, exemption 1).
(def ^{:stratum 0} entry-suffix
  "What follows the sequence number in an entry file's name: an entry
   holds one EDN map."
  ".edn")

(def ^{:stratum 0} temporary-suffix
  "What ends a temporary file's name. No entry file's name ends in it."
  ".tmp")

(defn ^{:stratum 0} strict-utf8
  "`bytes` as text, or nil unless they are UTF-8."
  [^bytes bytes]
  (try
    (str (.decode (-> StandardCharsets/UTF_8
                      .newDecoder
                      (.onMalformedInput CodingErrorAction/REPORT)
                      (.onUnmappableCharacter CodingErrorAction/REPORT))
                  (ByteBuffer/wrap bytes)))
    (catch CharacterCodingException _ nil)))

(defn ^{:stratum 0} confirmed
  "`answer` once `file` and its directory entries are on stable storage,
   or the store's anomaly when they cannot be forced there."
  [^File file answer]
  (let [forced (durability/confirm! file)]
    (if (anomaly/anomaly? forced)
      (anomalies/store-unavailable :confirm file (:anomaly/message forced))
      answer)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} entry-file
  ^File [^File dir sequence]
  (File. dir (str sequence entry-suffix)))

(defn ^{:stratum 1} temporary-file
  "A fresh temporary file for entry `sequence` in `dir`. Its leading dot
   and suffix keep it apart from every entry file."
  ^File [^File dir sequence]
  (File. dir (str "." sequence "." (random-uuid) temporary-suffix)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-entry
  "The text of entry `sequence` in `dir`: nil when there is none, the
   chain broken there when its bytes are not UTF-8, which no sink writes,
   or the store's anomaly when it cannot be read."
  [^File dir sequence]
  (let [file (entry-file dir sequence)]
    (try
      (or (strict-utf8 (Files/readAllBytes (.toPath file)))
          (anomalies/chain-broken sequence :chain/unreadable))
      (catch NoSuchFileException _ nil)
      (catch Exception e
        (anomalies/store-unavailable :read file (ex-message e))))))

(defn ^{:stratum 2} write-entry!
  "Store `text` as entry `sequence` in `dir` unless one is there: true,
   `sequence-taken` when one is, or the store's anomaly. A taken entry is
   forced to stable storage too: it may be another append's, linked but
   not yet forced, that this append is about to rely on. One found at the
   start is forced without writing a file, so a full disk does not stop it."
  [^File dir sequence text]
  (let [target (entry-file dir sequence)
        tmp (temporary-file dir sequence)
        taken (delay (confirmed target (anomalies/sequence-taken sequence)))]
    (if (.exists target)
      @taken
      (try
        (.mkdirs dir)
        (let [written (durability/write-new-text! tmp text)]
          (if (anomaly/anomaly? written)
            (anomalies/store-unavailable :write tmp (:anomaly/message written))
            (do (Files/createLink (.toPath target) (.toPath tmp))
                (confirmed target true))))
        (catch FileAlreadyExistsException _ @taken)
        (catch Exception e
          (anomalies/store-unavailable :write target (ex-message e)))
        (finally (.delete tmp))))))

(comment
  (read-entry (File. "/tmp/audit-sink-repl") 1))
