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
(ns ai.miniforge.worker-model.placement-ledger
  "Partition cleanup evidence from policies and bearer records."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.readiness-settings :as readiness]
   [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute BasicFileAttributes FileAttribute]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} anchor-key [:worker-model/placement-partition])

(defn- ^{:stratum 0} unavailable []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

(defn- ^{:stratum 0} probe-result! [run!]
  (let [{:readiness/keys [retry-budget-ms retry-pause-ms]} @readiness/defaults
        deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS retry-budget-ms))]
    (loop [answer (run!)]
      (if (and (contains? #{:anomalies.execution-grant/admission-busy :anomalies.agent-environment/ledger-conflict}
                          (anomaly/subtype answer))
               (< (System/nanoTime) deadline))
        (do (Thread/sleep (long retry-pause-ms)) (recur (run!)))
        (true? answer)))))

(defn- ^{:stratum 0} partition-identity [directory]
  (try
    (let [directory-attributes (Files/readAttributes (.toPath (io/file directory)) BasicFileAttributes
                                                      (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
          id (when (.isDirectory ^BasicFileAttributes directory-attributes)
               (some-> (.fileKey ^BasicFileAttributes directory-attributes) str))
          marker (.toPath (io/file directory ".placement-generation"))
          attributes (Files/readAttributes marker BasicFileAttributes (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))]
      (when (and id (.isRegularFile ^BasicFileAttributes attributes) (= 36 (.size ^BasicFileAttributes attributes)))
        (let [generation (with-open [input (Files/newInputStream marker (into-array java.nio.file.OpenOption [LinkOption/NOFOLLOW_LINKS]))]
                           (String. (.readNBytes input 37) java.nio.charset.StandardCharsets/UTF_8))]
          (when (re-matches #"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}" generation)
            {:partition/identity id :partition/generation generation}))))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} publish-marker! [directory marker]
  (let [staged (io/file (.getParentFile (io/file directory)) (str ".placement-marker-" (random-uuid) ".tmp"))]
    (try
      (anomaly/let-ok [_ (durability/write-new-text! staged (str (random-uuid)))]
        (Files/createLink (.toPath (io/file marker)) (.toPath staged))
        true)
      (catch Exception _ (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))
      (finally (.delete staged)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} bounded-probe
  "A function that says whether RUN! answers true. RUN! runs on its own
   thread, one at a time: a call made while it runs waits for the same answer.
   Each call waits at most WAIT-MS and answers false when none has come.
   `hosted-authority` passes its `:readiness-wait-ms`, whose default is in
   `config/worker-model/readiness.edn`."
  [run! wait-ms]
  (let [flight (atom nil)]
    (fn []
      (let [answer (loop []
                     (if-let [active @flight]
                       active
                       (let [started (promise)]
                         (if (compare-and-set! flight nil started)
                           (do
                             (doto (Thread. ^Runnable (fn []
                                                        (let [result (volatile! false)]
                                                          (try (vreset! result (probe-result! run!))
                                                               (catch Exception _ nil)
                                                               (finally
                                                                 (compare-and-set! flight started nil)
                                                                 (deliver started @result))))))
                               (.setDaemon true)
                               (.start))
                             started)
                           (recur)))))]
        (true? (deref answer wait-ms false))))))

(defn- ^{:stratum 1} checked! [owner root-ledger directory expected run!]
  (grant/with-model-controls! owner
    #(let [current? (fn []
                      (and (= expected (partition-identity directory))
                           (= expected (:ledger/entry (store/read-entry root-ledger anchor-key)))))]
       (if (current?)
         (let [result (run!)]
           (if (current?) result (unavailable)))
         (unavailable)))))

(defn- ^{:stratum 1} anchored! [owner root-ledger directory]
  (grant/with-model-admission! owner [(effect/attempt-id anchor-key 0)]
    (fn [_]
      (let [stored (store/read-entry root-ledger anchor-key)
            existing (:ledger/entry stored)
            physical (partition-identity directory)]
        (cond
          (anomaly/anomaly? stored)
          (if physical
            (let [recovered (control/resume-pending! root-ledger anchor-key physical)]
              (if (:ledger/revision recovered) physical (or recovered stored)))
            stored)

          existing (if (= existing physical) existing (unavailable))

          :else
          (let [marker (io/file directory ".placement-generation")
                safe-to-initialize? (try
                                      (let [path (.toPath (io/file directory))]
                                        (when (Files/notExists path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
                                          (Files/createDirectory path (make-array FileAttribute 0)))
                                        (let [contents (.listFiles (io/file directory))]
                                          (and (Files/isDirectory path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])) contents
                                               (or (zero? (alength contents)) (= [marker] (vec contents))))))
                                      (catch Exception _ false))]
            (if safe-to-initialize?
              (anomaly/let-ok [_ (when (Files/notExists (.toPath marker) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
                                   (publish-marker! directory marker))
                               id (or (partition-identity directory) (unavailable))
                               _ (durability/confirm! marker)
                               _ (if (= id (partition-identity directory)) true (unavailable))
                               _ (store/write-entry! root-ledger anchor-key nil id)]
                id)
              (unavailable))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open [owner root-ledger]
  (let [directory (io/file (grant/model-control-directory owner) "placements")]
    (anomaly/let-ok [id (grant/with-model-controls! owner #(anchored! owner root-ledger directory))]
      (let [ledger (control/open owner (str directory))
            checked (partial checked! owner root-ledger directory id)]
        (reify store/LedgerStore
          (read-entry [_ k] (checked #(store/read-entry ledger k)))
          (write-entry! [_ k rev entry] (checked #(store/write-entry! ledger k rev entry)))
          (entries [_] (checked #(store/entries ledger)))
          store/WriteProbe
          (probe-write! [_ k] (checked #(store/probe-write! ledger k)))
          control/ScopedEntries
          (entries-for [_ prefix] (checked #(control/entries-for ledger prefix)))
          control/WorkerRecordRecovery
          (recover-worker-record! [_ k] (checked #(control/recover-worker-record! ledger k)))
          control/PendingPublication
          (resume-pending! [_ k entry] (checked #(control/resume-pending! ledger k entry)))
          (resume-unconfirmed-create! [_ k entry] (checked #(control/resume-unconfirmed-create! ledger k entry)))
          (replace-pending-create! [_ k entry] (checked #(control/replace-pending-create! ledger k entry)))
          (replace-pending-update! [_ k entry] (checked #(control/replace-pending-update! ledger k entry))))))))
