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
(ns ai.miniforge.agent-environment.ledger-transfer-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.agent-environment.ledger.codec :as codec]
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.ledger.transfer :as transfer]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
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

(defn- ^{:stratum 0} ledger-of [w] (get-in w [:c :controller/ledger]))

(defn- ^{:stratum 0} by-key
  [s]
  (into {} (map (juxt :ledger/key :ledger/entry)) (store/entries s)))

(defn- ^{:stratum 0} rewritten!
  [file f]
  (disk/write-document! (io/file file) (f (disk/read-document (io/file file)))))

(defn- ^{:stratum 0} redigested
  [doc]
  (assoc doc :ledger-export/digest (transfer/digest-of (:ledger-export/records doc))))

(def ^{:stratum 0} bare-key
  "A key no request names: only the store under test ever sees it."
  [:tenant :run :task])

(defn- ^{:stratum 0} keyed-entry
  "An entry whose request names key `k`, so a controller reads it there."
  [[tenant run task]]
  {:entry/request {:environment/tenant-id tenant :environment/run-id run :environment/task-id task}})

(def ^{:stratum 0} lost-acks
  "Writes that land but report the store unavailable, as a record renamed
   into place whose directory sync then failed, before one is acknowledged."
  2)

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

(defn- ^{:stratum 0} unacknowledged
  "`inner`, whose next `losses` writes land but report the store unavailable."
  [inner losses]
  (let [left (atom losses)]
    (reify store/LedgerStore
      (read-entry [_ k] (store/read-entry inner k))
      (write-entry! [_ k revision entry]
        (let [written (store/write-entry! inner k revision entry)]
          (if (pos? (first (swap-vals! left dec))) faults/down written)))
      (entries [_] (store/entries inner)))))

(def ^{:stratum 0} date-change-ms 1000)

(defn- ^{:stratum 0} with-escaped-surrogate
  "Export `text` with its first entry marked by an escaped unpaired
   surrogate, which EDN reads but no UTF-8 can hold."
  [text]
  (str/replace-first text ":entry/request " ":entry/marks \"\\uD800\" :entry/request "))

(defn- ^{:stratum 0} marked
  [marks doc]
  (assoc-in doc [:ledger-export/records 0 :ledger/entry :entry/marks] marks))

(defn- ^{:stratum 0} sql-date-expiry
  "`request` expiring at the same moment as a `java.sql.Date`, an `inst?`
   whose `toInstant` throws."
  [request]
  (update request :environment/expires-at #(java.sql.Date. (inst-ms %))))

(defn- ^{:stratum 0} state-changed
  [doc]
  (assoc-in doc [:ledger-export/records 0 :ledger/entry :entry/state] :state/released))

(defn- ^{:stratum 0} record-doubled
  [doc]
  (let [records (into (:ledger-export/records doc) (:ledger-export/records doc))]
    (assoc doc :ledger-export/records records :ledger-export/digest (transfer/digest-of records))))

(defn- ^{:stratum 0} later-format
  [doc]
  (assoc doc :ledger-export/format (inc transfer/export-format) :ledger-export/later-key true))

(defn- ^{:stratum 0} digest-dropped [doc] (dissoc doc :ledger-export/digest))

(defn- ^{:stratum 0} moved-to
  "The export with its first record under `tenant`'s key, and the tenant
   of its entry's request or lease, as `parts` names, changed with it."
  [tenant parts doc]
  (let [entry [:ledger-export/records 0 :ledger/entry]]
    (cond-> (assoc-in doc [:ledger-export/records 0 :ledger/key 0] tenant)
      (parts :request) (assoc-in (conj entry :entry/request :environment/tenant-id) tenant)
      (parts :lease) (assoc-in (conj entry :entry/environment :environment/lease :lease/tenant-id) tenant))))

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

(defn- ^{:stratum 1} file-world
  "A world over a counted fake provider whose controller keeps its leases
   in a file ledger."
  []
  (let [calls (atom {})]
    (assoc (fx/world (faults/counting (env/fake-provider) calls (atom {})) :isolation/shared-kernel (env/file-ledger (temp-dir)))
           :calls calls)))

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

(defn- ^{:stratum 1} untrusted-exports
  [w]
  (let [tenant-b (:acting/tenant-id (:b w))]
    [[:ledger-export/digest-mismatch state-changed]
     [:ledger-export/misplaced-entry (comp redigested (partial moved-to tenant-b #{:lease}))]
     [:ledger-export/misplaced-entry (comp redigested (partial moved-to tenant-b #{:request}))]
     [:ledger-export/duplicate-key record-doubled]
     [:ledger-export/unsupported-format later-format]
     [:ledger-export/malformed digest-dropped]]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-restored-ledger-serves-the-same-lease-to-the-same-tenant
  (let [w (file-world)
        req (fx/request w (:a w))
        acquired (fx/acquire w (:a w) req)
        lease (:environment/lease acquired)
        file (export-path)
        exported (env/export-ledger! (ledger-of w) file)
        target (env/file-ledger (temp-dir))]
    (is (= 1 (:ledger-export/count exported)))
    (is (= {:ledger-restore/written [(lease/request-key req)] :ledger-restore/unchanged []}
           (env/restore-ledger! target file)))
    (is (= (by-key (ledger-of w)) (by-key target)))
    (testing "given a fresh controller over the restored store → the lease runs for its tenant alone"
      (let [c (faults/controller-over w target)]
        (is (zero? (:exec/exit (env/exec! c (:a w) lease fx/probe-command))))
        (is (= :anomalies.agent-environment/forged-tenant (reason (env/exec! c (:b w) lease fx/probe-command))))
        (is (= acquired (faults/reacquire w c req)))
        (is (= 1 (:provision! @(:calls w))))))
    (testing "given the restored store exported → the same digest"
      (is (= (:ledger-export/digest exported) (:ledger-export/digest (env/export-ledger! target (export-path))))))))

(deftest ^{:stratum 2} test-a-provision-in-flight-at-export-is-adopted-not-resubmitted
  (let [w (outage-world)
        req (fx/request w (:a w))
        file (export-path)
        target (env/memory-ledger)]
    (swap! (:faults w) assoc :writes 1)
    (fx/acquire w (:a w) req)
    (swap! (:faults w) assoc :writes nil)
    (env/export-ledger! (:inner w) file)
    (env/restore-ledger! target file)
    (let [adopted (faults/reacquire w (faults/controller-over w target {:clock faults/later}) req)]
      (is (= 1 (:provision! @(:calls w))))
      (is (= #{(:environment/namespace adopted)} (fake/live-namespaces (:fake w))))
      (is (= :state/provisioned (:entry/state (ledger/entry target (lease/request-key req))))))))

(deftest ^{:stratum 2} test-a-sql-date-expiry-exports-and-restores
  (let [w (fx/world (env/fake-provider) :isolation/shared-kernel)
        req (sql-date-expiry (fx/request w (:a w)))
        acquired (fx/acquire w (:a w) req)
        file (export-path)
        target (env/memory-ledger)]
    (is (= 1 (:ledger-export/count (env/export-ledger! (ledger-of w) file))))
    (env/restore-ledger! target file)
    (is (= (by-key (ledger-of w)) (by-key target)))
    (is (= acquired (faults/reacquire w (faults/controller-over w target) req)))))

(deftest ^{:stratum 2} test-a-restore-never-overwrites-what-the-store-holds
  (let [w (file-world)
        reqs [(fx/request w (:a w)) (fx/request w (:a w))]
        ks (set (map lease/request-key reqs))
        file (export-path)]
    (run! #(fx/acquire w (:a w) %) reqs)
    (env/export-ledger! (ledger-of w) file)
    (testing "given one export restored twice → the second finds every key already restored"
      (let [target (env/memory-ledger)]
        (is (= ks (set (:ledger-restore/written (env/restore-ledger! target file)))))
        (is (= [[] ks] ((juxt :ledger-restore/written (comp set :ledger-restore/unchanged)) (env/restore-ledger! target file))))))
    (testing "given a store holding another entry for one key → refused before any write"
      (let [target (env/memory-ledger)
            k (first ks)
            held {:entry/state :state/released}]
        (store/write-entry! target k nil held)
        (let [result (env/restore-ledger! target file)]
          (is (= :anomalies.agent-environment/ledger-restore-conflict (reason result)))
          (is (= [k] (get-in result [:anomaly/data :ledger/keys]))))
        (is (= {k held} (by-key target)))))))

(deftest ^{:stratum 2} test-a-date-that-refuses-an-instant-exports-as-a-plain-date
  (doseq [at [(java.sql.Time. 0) instantless-date]]
    (let [s (env/memory-ledger)]
      (store/write-entry! s bare-key nil (assoc (keyed-entry bare-key) :entry/requested-at at))
      (is (= 1 (:ledger-export/count (env/export-ledger! s (export-path))))))))

(deftest ^{:stratum 2} test-a-restore-reports-only-what-the-store-acknowledged
  (let [w (file-world)
        req (fx/request w (:a w))
        k (lease/request-key req)
        file (export-path)
        inner (env/memory-ledger)
        target (unacknowledged inner lost-acks)]
    (fx/acquire w (:a w) req)
    (env/export-ledger! (ledger-of w) file)
    (testing "given each write landing unacknowledged → every restore reports the store's refusal"
      (dotimes [_ lost-acks]
        (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/restore-ledger! target file))))))
    (testing "given the store acknowledging again → the entry is written once more and reported"
      (is (= {:ledger-restore/written [] :ledger-restore/unchanged [k]} (env/restore-ledger! target file)))
      (is (= (inc lost-acks) (:ledger/revision (store/read-entry inner k)))))))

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

(deftest ^{:stratum 2} test-a-restore-the-store-interrupts-finishes-when-run-again
  (let [w (file-world)
        file (export-path)
        faults (atom {:reads? true :writes 1})
        target (faults/flaky (env/memory-ledger) faults)]
    (dotimes [_ 2] (fx/acquire w (:a w) (fx/request w (:a w))))
    (env/export-ledger! (ledger-of w) file)
    (let [interrupted (env/restore-ledger! target file)]
      (is (= :anomalies.agent-environment/ledger-unavailable (reason interrupted)))
      (is (= 1 (count (get-in interrupted [:anomaly/data :ledger-restore/written])))))
    (swap! faults assoc :writes nil)
    (is (= [1 1] ((juxt (comp count :ledger-restore/written) (comp count :ledger-restore/unchanged))
                  (env/restore-ledger! target file))))))

(deftest ^{:stratum 2} test-an-export-it-cannot-trust-writes-nothing
  (let [w (file-world)]
    (fx/acquire w (:a w) (fx/request w (:a w)))
    (doseq [[expected edit] (untrusted-exports w)]
      (testing (str "given an export refused as " expected " → nothing written")
        (let [file (export-path)
              target (env/memory-ledger)]
          (env/export-ledger! (ledger-of w) file)
          (rewritten! file edit)
          (let [result (env/restore-ledger! target file)]
            (is (= [:anomalies.agent-environment/ledger-export-invalid expected] [(reason result) (detail result)])))
          (is (empty? (store/entries target))))))
    (testing "given a missing file, or content after the export → unreadable"
      (let [file (export-path)]
        (is (= :ledger-export/unreadable (detail (env/restore-ledger! (env/memory-ledger) file))))
        (env/export-ledger! (ledger-of w) file)
        (spit file " {}" :append true)
        (is (= :ledger-export/unreadable (detail (env/restore-ledger! (env/memory-ledger) file))))))
    (testing "given an escaped string with no UTF-8 form → unencodable, nothing written"
      (let [file (export-path)
            target (env/memory-ledger)]
        (env/export-ledger! (ledger-of w) file)
        (spit file (with-escaped-surrogate (slurp file)))
        (is (= :ledger-export/unencodable (detail (env/restore-ledger! target file))))
        (is (empty? (store/entries target)))))))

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
