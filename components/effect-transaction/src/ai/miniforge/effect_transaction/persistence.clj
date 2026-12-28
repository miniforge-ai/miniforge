;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.effect-transaction.persistence
  "Atomic filesystem publication and per-transaction locking."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.stored-bytes :as stored-bytes]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [ai.miniforge.file-durability.interface :as durability]
   [clojure.java.io :as io])
  (:import
   [java.io File]
   [java.nio.channels FileChannel]
   [java.nio.file FileAlreadyExistsException Files StandardCopyOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} record-file
  ^File [dir id]
  (io/file dir (str id ".edn")))

(defn- ^{:stratum 0} lock-file
  ^File [dir id]
  (io/file dir (str id ".lock")))

(defn- ^{:stratum 0} temp-file
  ^File [^File target]
  (io/file (.getParentFile target)
           (str (.getName target) "." (random-uuid) ".tmp")))

(defn- ^{:stratum 0} read-failure
  [^File file ex]
  (anomaly/sub-anomaly :fault
                       :anomalies.effect-transaction/read-failed
                       (msg/t :store/read-failed)
                       {:effect/path (.getPath file)
                        :exception/message (some-> ex ex-message)}))

(defn- ^{:stratum 0} write-failure
  [^File file ex]
  (anomaly/sub-anomaly :fault
                       :anomalies.effect-transaction/write-failed
                       (msg/t :store/write-failed)
                       {:effect/path (.getPath file)
                        :exception/message (some-> ex ex-message)}))

(defn- ^{:stratum 0} id-conflict
  [record]
  (anomaly/sub-anomaly :conflict
                       :anomalies.effect-transaction/id-conflict
                       (msg/t :proposal/id-conflict)
                       {:effect/id (:effect/id record)}))

(defn- ^{:stratum 0} unstorable
  [record]
  (anomaly/sub-anomaly :invalid-input
                       :anomalies.effect-transaction/unstorable
                       (msg/t :store/unstorable)
                       {:effect/id (:effect/id record)}))

(defn- ^{:stratum 0} lock-conflict
  [id]
  (anomaly/sub-anomaly :conflict
                       :anomalies.effect-transaction/lock-conflict
                       (msg/t :store/lock-conflict)
                       {:effect/id id}))

(defn- ^{:stratum 0} anomaly-value
  [value]
  (when (anomaly/anomaly? value) value))

(defn- ^{:stratum 0} link-target!
  [^File tmp ^File target]
  (Files/createLink (.toPath target) (.toPath tmp)))

(defn- ^{:stratum 0} move-target!
  [^File tmp ^File target]
  (Files/move (.toPath tmp)
              (.toPath target)
              (into-array java.nio.file.CopyOption
                          [StandardCopyOption/ATOMIC_MOVE
                           StandardCopyOption/REPLACE_EXISTING])))

(defn- ^{:stratum 0} publish-record! [^File tmp ^File target stored bytes publish!]
  (io/make-parents target)
  (if (:effect/owner-store-id stored)
    (do
      (Files/createFile (.toPath tmp) (make-array java.nio.file.attribute.FileAttribute 0))
      (anomaly/let-ok [_ (durability/publish-bytes! tmp bytes #(do (publish! tmp target) target))]
        stored))
    (do (io/copy bytes tmp)
        (publish! tmp target)
        stored)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-file
  "The record `file` holds, or a `read-failed` anomaly when its bytes do not
   read as one. The store bounds what it writes (`wire-text/past-bound`), but
   a file it did not write can nest deep enough to overflow the EDN reader."
  [^File file]
  ;; Plain try: effect-transaction has no slingshot dependency (rule 211, case 1).
  (try
    (stored-bytes/decode (Files/readAllBytes (.toPath file)))
    (catch Exception ex
      (read-failure file ex))
    ;; Rule 211: the one StackOverflowError catch in this component. These
    ;; bytes come from disk, not from data `past-bound` checked, so a file
    ;; nested this deep is corrupt input. The reader's frames have unwound
    ;; by the time this runs, so the store can return the anomaly.
    ;; Matched by name: Babashka 1.12.215 cannot resolve the class symbol.
    (catch Throwable t
      (if (= "java.lang.StackOverflowError" (.getName ^Class (class t)))
        (read-failure file t)
        (throw t)))))

(defn- ^{:stratum 1} persist!
  "Write the bytes of `record`, with every instant an Instant as a later
   read gives it back, through `publish!`. Returns that record, so it can
   be the next transition's expected value. Refuses as `:invalid-input`,
   writing nothing, a record nested past `wire-text/max-depth`, holding
   more than `wire-text/max-parts` parts, holding a symbol or keyword whose
   printed text does not read back as itself, text with an unpaired
   surrogate, or a value that is not plain EDN data, which could overflow
   the stack or never end, checked before anything walks it; and one whose
   bytes would read back as another record or not at all."
  [^File target record publish!]
  (let [^File tmp (temp-file target)]
    ;; Plain try: effect-transaction has no slingshot dependency (rule 211, case 1).
    (try
      (if-let [bound (wire-text/past-bound record)]
        (wire-text/bound-refusal record bound)
        (let [stored (wire-text/normalize-instants record)]
          (if-let [bs (stored-bytes/lossless stored)]
            (publish-record! tmp target stored bs publish!)
            (unstorable record))))
      (catch FileAlreadyExistsException _
        (id-conflict record))
      (catch Exception ex
        (write-failure target ex))
      (finally
        (.delete tmp)))))

(defn- ^{:stratum 1} open-channel
  [^File file options]
  (try
    (io/make-parents file)
    (FileChannel/open (.toPath file) options)
    (catch Exception ex
      (write-failure file ex))))

(defn- ^{:stratum 1} attempt-lock
  [^FileChannel channel ^File file id]
  (try
    (or (.tryLock channel) (lock-conflict id))
    (catch Exception ex
      ;; Babashka does not expose OverlappingFileLockException as a
      ;; resolvable class, so keep this JVM/BB-compatible boundary check.
      (if (= "java.nio.channels.OverlappingFileLockException"
             (.getName (class ex)))
        (lock-conflict id)
        (write-failure file ex)))))

(defn- ^{:stratum 1} list-files
  [^File directory]
  (try
    (if (.isDirectory directory)
      (or (.listFiles directory) (read-failure directory nil))
      [])
    (catch Exception ex
      (read-failure directory ex))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create!
  "Publish a new record, refusing one whose bytes would not read back
   unchanged: commit checks the proposal it reads, so it must read back
   as it was proposed."
  [dir record]
  (persist! (record-file dir (:effect/id record)) record link-target!))

(defn ^{:stratum 2} replace!
  "Replace a record with a lifecycle change, refusing one whose bytes would
   not read back unchanged, as `create!` does, so a later read gives back
   the record this one returns. A refused change writes nothing, so the
   record keeps its last state. A fired effect whose outcome is refused
   stays `:committing`, which `reconcile!` can still settle."
  [dir record]
  (persist! (record-file dir (:effect/id record)) record move-target!))

(defn ^{:stratum 2} with-record-lock
  [dir id thunk]
  (let [^File file (lock-file dir id)
        options (into-array StandardOpenOption
                            [StandardOpenOption/CREATE
                             StandardOpenOption/WRITE])
        opened (open-channel file options)]
    (if (anomaly/anomaly? opened)
      opened
      (with-open [^FileChannel channel opened]
        (let [lock (attempt-lock channel file id)]
          (if (anomaly/anomaly? lock)
            lock
            ;; Closing this dedicated channel releases its lock on every exit.
            ;; FileLockImpl.release is not exposed by Babashka.
            (thunk)))))))

(defn ^{:stratum 2} read-record
  [dir id]
  (let [^File file (record-file dir id)]
    (when (.exists file)
      (read-file file))))

(defn ^{:stratum 2} list-records
  [dir]
  (let [^File directory (io/file dir)
        files (list-files directory)
        xform (comp (filter #(.endsWith (.getName ^File %) ".edn"))
                    (map read-file))]
    (if (anomaly/anomaly? files)
      files
      (let [records (into [] xform files)]
        (or (some anomaly-value records) records)))))

(comment
  (read-record "/tmp/fx-store" (random-uuid)))
