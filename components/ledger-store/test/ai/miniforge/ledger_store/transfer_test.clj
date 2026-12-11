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
(ns ai.miniforge.ledger-store.transfer-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.codec :as codec]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.fixtures :as env]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "ledger-transfer-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} detail [result] (get-in result [:anomaly/data :ledger-export/detail]))

(defn- ^{:stratum 0} rewritten!
  [file f]
  (disk/write-document! (io/file file) (f (disk/read-document (io/file file)))))

(def ^{:stratum 0} bare-key
  "A key no request names: only the store under test ever sees it."
  [:tenant :run :task])

(defn- ^{:stratum 0} keyed-entry
  "An entry whose request names key `k`, so a controller reads it there."
  [[tenant run task]]
  {:entry/request {:environment/tenant-id tenant :environment/run-id run :environment/task-id task}})

(def ^{:stratum 0} instantless-date
  "A `Date` subclass outside the JDK whose `toInstant` throws, as
   `java.sql.Date`'s does."
  (proxy [Date] [0] (toInstant [] (throw (UnsupportedOperationException.)))))

(def ^{:stratum 0} exportable-marks
  "Marks an export must digest as restore reads them. The content hash
   throws for a Date and an Instant for one moment, unequal so one set
   holds both, and for `Instant/MAX`, and reads a set of 1 and 1.0 like
   one of 1.0. A sorted set reads back as a hash set printed in another order."
  [(hash-set (Date. 0) Instant/EPOCH) #{Instant/MAX} #{1 1.0} (sorted-set "e" "b" "a" "d" "c" "f")])

(def ^{:stratum 0} unpaired-surrogate
  "A string with no UTF-8 form."
  (str (char 0xD800)))

(def ^{:stratum 0} date-change-ms 1000)

(defn- ^{:stratum 0} marked
  [marks doc]
  (assoc-in doc [:ledger-export/records 0 :ledger/entry :entry/marks] marks))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} encode-then-change
  "`encode`, which after its first call moves Date `at` on by
   `date-change-ms`, as a caller changing a Date while export runs."
  [encode ^Date at]
  (let [calls (atom 0)]
    (fn [x]
      (let [bytes (encode x)]
        (when (= 1 (swap! calls inc)) (.setTime at (+ (.getTime at) date-change-ms)))
        bytes))))

(defn- ^{:stratum 1} export-path [] (str (io/file (temp-dir) "ledger-export.edn")))

(defn- ^{:stratum 1} holding
  "A memory ledger holding an entry under each key in `ks`, written in order."
  [ks]
  (let [s (env/memory-ledger)]
    (doseq [k ks] (store/write-entry! s k nil (keyed-entry k)))
    s))

(def ^{:stratum 1} unexportable-entries
  "Each entry export refuses, with the detail it refuses it under: one
   restore would refuse as misplaced, one with no UTF-8 form, one EDN
   cannot read, and one that would not read back as written."
  [[{:entry/state :state/released} :ledger/misplaced-entry]
   [(assoc (keyed-entry bare-key) :entry/marks unpaired-surrogate) :ledger/unencodable]
   [(assoc (keyed-entry bare-key) :entry/marks (Object.)) :ledger/unencodable]
   [(assoc (keyed-entry bare-key) :entry/requested-at (java.sql.Timestamp. 0)) :ledger/round-trip-mismatch]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-date-that-refuses-an-instant-exports-as-a-plain-date
  (doseq [at [(java.sql.Time. 0) instantless-date]]
    (let [s (env/memory-ledger)]
      (store/write-entry! s bare-key nil (assoc (keyed-entry bare-key) :entry/requested-at at))
      (is (= 1 (:ledger-export/count (env/export-ledger! s (export-path))))))))

(deftest ^{:stratum 2} test-an-entry-restore-could-not-take-is-not-exported
  (doseq [[entry expected] unexportable-entries]
    (let [s (env/memory-ledger)
          file (export-path)]
      (store/write-entry! s bare-key nil entry)
      (let [result (env/export-ledger! s file)]
        (is (= [:anomalies.agent-environment/ledger-unavailable expected]
               [(reason result) (get-in result [:anomaly/data :ledger/detail])])))
      (is (not (.exists (io/file file)))))))

(deftest ^{:stratum 2} test-keys-whose-ids-print-alike-export-in-one-order
  (let [ids [(random-uuid) (random-uuid) (random-uuid)]
        ks [ids (mapv str ids)]]
    (is (= (:ledger-export/digest (env/export-ledger! (holding ks) (export-path)))
           (:ledger-export/digest (env/export-ledger! (holding (reverse ks)) (export-path)))))))

(deftest ^{:stratum 2} test-a-key-without-an-entry-is-not-exported
  (let [s (env/memory-ledger)
        file (export-path)]
    (store/write-entry! s bare-key nil nil)
    (is (zero? (:ledger-export/count (env/export-ledger! s file))))
    (is (= {:ledger-restore/written [] :ledger-restore/unchanged []} (env/restore-ledger! (env/memory-ledger) file)))))

(deftest ^{:stratum 2} test-marks-export-and-restore-as-written
  (doseq [marks exportable-marks]
    (let [s (env/memory-ledger)
          file (export-path)
          target (env/memory-ledger)
          entry (assoc (keyed-entry bare-key) :entry/marks marks)]
      (store/write-entry! s bare-key nil entry)
      (is (= 1 (:ledger-export/count (env/export-ledger! s file))) (pr-str marks))
      (is (= {:ledger-restore/written [bare-key] :ledger-restore/unchanged []} (env/restore-ledger! target file)))
      (is (= entry (:ledger/entry (store/read-entry target bare-key)))))))

(deftest ^{:stratum 2} test-a-set-of-1-and-1-0-cut-to-1-0-is-refused
  (let [s (env/memory-ledger)
        file (export-path)]
    (store/write-entry! s bare-key nil (assoc (keyed-entry bare-key) :entry/marks #{1 1.0}))
    (env/export-ledger! s file)
    (rewritten! file (partial marked #{1.0}))
    (is (= :ledger-export/digest-mismatch (detail (env/restore-ledger! (env/memory-ledger) file))))))

(deftest ^{:stratum 2} test-a-date-changed-during-export-leaves-the-export-as-digested
  (let [s (env/memory-ledger)
        at (Date. 0)
        file (export-path)
        target (env/memory-ledger)]
    (store/write-entry! s bare-key nil (assoc (keyed-entry bare-key) :entry/requested-at at))
    (with-redefs [codec/encode (encode-then-change codec/encode at)]
      (is (= 1 (:ledger-export/count (env/export-ledger! s file)))))
    (is (= {:ledger-restore/written [bare-key] :ledger-restore/unchanged []} (env/restore-ledger! target file)))
    (is (= (Date. 0) (:entry/requested-at (:ledger/entry (store/read-entry target bare-key)))))))
