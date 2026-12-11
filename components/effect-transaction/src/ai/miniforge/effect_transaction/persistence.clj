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
   [ai.miniforge.effect-transaction.codec :as codec]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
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

(defn- ^{:stratum 0} bound-refusal
  "The `:invalid-input` refusal for `record`, which passes `bound`, one of
   the bounds `wire-text/past-bound` names."
  [record bound]
  (let [[subtype message] (case bound
                            :depth [:anomalies.effect-transaction/too-deep :store/too-deep]
                            :parts [:anomalies.effect-transaction/too-large :store/too-large])
        bounds {:max-depth wire-text/max-depth :max-parts wire-text/max-parts}]
    (anomaly/sub-anomaly :invalid-input subtype (msg/t message bounds)
                         {:effect/id (:effect/id record)
                          :effect/max-depth wire-text/max-depth
                          :effect/max-parts wire-text/max-parts})))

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

(defn- ^{:stratum 0} write-record!
  "Write `record`, every instant in it an Instant, to `tmp` and publish it as
   `target` through `publish!`. Returns the record as written."
  [^File tmp ^File target record publish!]
  (let [stored (wire-text/normalize-instants record)]
    (io/make-parents target)
    (spit tmp (wire-text/print-wire (codec/->wire stored)) :encoding "UTF-8")
    (publish! tmp target)
    stored))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-file
  [^File file]
  ;; Plain try: effect-transaction has no slingshot dependency (rule 211, case 1).
  (try
    (codec/<-wire (wire-text/read-wire (slurp file :encoding "UTF-8")))
    (catch Exception ex
      (read-failure file ex))))

(defn- ^{:stratum 1} persist!
  "Publish `record` through `publish!`. Returns it with every instant an
   Instant, as a later read gives it back, so it can be the next
   transition's expected value. A record nested past
   `wire-text/max-depth`, or holding more than `wire-text/max-parts` parts,
   is refused as `:invalid-input` and nothing is written: writing it could
   overflow the stack or never end."
  [^File target record publish!]
  (let [^File tmp (temp-file target)]
    ;; Plain try: effect-transaction has no slingshot dependency (rule 211, case 1).
    (try
      (if-let [bound (wire-text/past-bound record)]
        (bound-refusal record bound)
        (write-record! tmp target record publish!))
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
  [dir record]
  (persist! (record-file dir (:effect/id record)) record link-target!))

(defn ^{:stratum 2} replace!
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
