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
(ns ai.miniforge.ledger-store.interface-test
  "Each store through the interface: compare-and-set, read-back, listing,
   and for the durable stores a reopen and a write that fails once placed;
   boundary validation; and export and restore deciding placement by the
   check their caller passes."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.fixtures :refer [arrived? arriving failing-placements forcing-failed latch-timeout-ms pausing
                                               placed-then-failing]]
   [ai.miniforge.ledger-store.interface :as sut]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k [:tenant :run :task])

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "ledger-store-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} detail [result] (get-in result [:anomaly/data :ledger-export/detail]))

(defn- ^{:stratum 0} ledger-detail [result] (get-in result [:anomaly/data :ledger/detail]))

(def ^{:stratum 0} never (constantly false))

(def ^{:stratum 0} always (constantly true))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} durable-stores
  "Each durable store's name and a fn opening it over one fresh directory."
  []
  [[:file (partial sut/file-ledger (temp-dir))]
   [:journal (partial sut/journal-ledger (temp-dir))]])

(defn- ^{:stratum 1} first-write-left-unsettled!
  "Fail `s`'s first write of `k` once its record is placed, and the forcing of
   its removal: the record is gone, but not durably, so `k` is unsettled."
  [s]
  (with-redefs [durability/publish-bytes! (failing-placements 1)
                durability/sync-ancestry! (constantly forcing-failed)]
    (store/write-entry! s k nil {:n 1})))

(defn- ^{:stratum 1} export-path [] (str (io/file (temp-dir) "export.edn")))

(defn- ^{:stratum 1} holding
  "A memory store holding `entry` under `k`."
  [entry]
  (doto (sut/memory-ledger) (store/write-entry! k nil entry)))

(deftest ^{:stratum 1} test-reading-an-unwritten-key-adds-no-file
  (doseq [open [sut/file-ledger sut/journal-ledger]
          :let [dir (io/file (temp-dir) "store")]]
    (testing "given no store directory → the key, its history and the listing are empty, and nothing is created"
      (is (= [store/absent [] []] [(store/read-entry (open dir) k) (sut/ledger-history dir k) (store/entries (open dir))]))
      (is (not (.exists dir))))
    (testing "given another key is stored → reading this one adds no lock file"
      (store/write-entry! (open dir) [:tenant :run :other] nil {:n 1})
      (let [before (set (.list dir))]
        (is (= [store/absent []] [(store/read-entry (open dir) k) (sut/ledger-history dir k)]))
        (is (= before (set (.list dir))))))))

(deftest ^{:stratum 1} test-replace-compares-the-entire-read
  (let [file (sut/file-ledger (temp-dir))
        pinned (sut/pin-store file (store/store-identity! file true))
        journal (sut/journal-ledger (temp-dir))]
    (is (not (satisfies? store/ReplaceEntry (sut/pin-store journal (store/store-identity! journal true)))))
    (doseq [db [(sut/memory-ledger) (sut/file-ledger (temp-dir)) pinned]]
      (let [replace! #(store/replace-entry! db k % {:n 2})
            conflict? #(= :anomalies.agent-environment/ledger-conflict (reason %))]
        (is (conflict? (replace! store/absent)))
        (is (= {:ledger/revision 1} (store/write-entry! db k nil {:n 1})))
        (let [row (store/read-entry db k)]
          (doseq [bad [nil (sorted-map "rev" 1) store/absent (dissoc row :ledger/entry) (assoc row :ledger/entry {:n 0})
                       (assoc row :ledger/revision 2) (assoc row :ledger/revision Long/MAX_VALUE)
                       (assoc row :ledger/key [:other])]]
            (is (conflict? (replace! bad)))
            (is (= row (store/read-entry db k))))
          (is (= {:ledger/revision 2} (replace! row)))
          (is (conflict? (replace! row)))
          (is (= {:ledger/revision 2 :ledger/entry {:n 2}} (store/read-entry db k))))))))

(deftest ^{:stratum 1} test-replace-refuses-incomparable-nested-keys
  (doseq [db [(sut/memory-ledger) (sut/file-ledger (temp-dir))]
          [key value expected] [[[:strings] (sorted-map "n" 1) {:n 0}]
                                [[:keywords] {:n 0} (sorted-map "n" 1)]]]
    (is (= {:ledger/revision 1} (store/write-entry! db key nil value)))
    (let [before (store/read-entry db key)]
      (is (= :anomalies.agent-environment/ledger-conflict
             (reason (store/replace-entry! db key (assoc before :ledger/entry expected) {:n 2}))))
      (is (= before (store/read-entry db key)))
      (is (= {:ledger/revision 2} (store/replace-entry! db key before {:n 2}))))))

(deftest ^{:stratum 1} test-compare-sorted-keys-by-value
  (let [db (sut/memory-ledger)
        value {:items [(sorted-map 1 :value) (sorted-set 1)]}
        replace! #(store/replace-entry! db k % {:done true})]
    (is (= {:ledger/revision 1} (store/write-entry! db k nil value)))
    (let [row (store/read-entry db k)]
      (doseq [bad [(assoc-in row [:ledger/entry :items 0] (sorted-map 1.0 :value))
                   (assoc-in row [:ledger/entry :items 1] (sorted-set 1.0))]]
        (is (= :anomalies.agent-environment/ledger-conflict (reason (replace! bad))))
        (is (= row (store/read-entry db k))))
      (is (= {:ledger/revision 2} (replace! row))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-pin-preserves-confirmation-support
  (doseq [[kind open] (durable-stores)]
    (testing (name kind)
      (let [db (open)
            pin (store/store-identity! db true)
            guarded (sut/pin-store db pin)
            row {:ledger/revision 1 :ledger/entry {:n 1}}]
        (is (sut/durable? guarded))
        (is (identical? guarded (sut/pin-store guarded pin)))
        (is (= (satisfies? store/ConfirmEntry db) (satisfies? store/ConfirmEntry guarded)))
        (is (= {:ledger/revision 1} (store/write-entry! guarded k nil {:n 1})))
        (is (= row (store/read-entry guarded k)))
        (is (= [(assoc row :ledger/key k)] (store/entries guarded)))
        (is (= pin (store/store-identity! guarded false)))
        (when (= :file kind)
          (is (= row (store/confirm-entry! guarded k row)))
          (is (= :anomalies.agent-environment/ledger-conflict
                 (reason (store/confirm-entry! guarded k (assoc row :ledger/revision 2))))))))))

(deftest ^{:stratum 2} test-each-store-compares-and-sets
  (doseq [[kind open] (into [[:memory sut/memory-ledger]] (durable-stores))]
    (testing (str kind)
      (let [s (open)]
        (is (= store/absent (store/read-entry s k)))
        (is (= {:ledger/revision 1} (store/write-entry! s k nil {:n 1})))
        (is (= :anomalies.agent-environment/ledger-conflict (reason (store/write-entry! s k nil {:n 2}))))
        (is (= {:ledger/revision 2} (store/write-entry! s k 1 {:n 2})))
        (is (= :anomalies.agent-environment/ledger-conflict (reason (store/write-entry! s k 1 {:n 3}))))
        (is (= {:ledger/entry {:n 2} :ledger/revision 2} (store/read-entry s k)))
        (is (= [{:ledger/key k :ledger/entry {:n 2} :ledger/revision 2}] (store/entries s)))))))

(deftest ^{:stratum 2} test-a-durable-store-refuses-a-first-write-it-could-not-undo
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given a first write whose removal was not forced → the key is refused, not read as absent")
      (let [s (open)
            failed (first-write-left-unsettled! s)]
        (is (some? (get-in failed [:anomaly/data :ledger/undo])))
        (is (= :ledger/undo-failed (ledger-detail (store/read-entry s k))))))))

(deftest ^{:stratum 2} test-a-durable-store-reopened-reads-what-was-acknowledged
  (doseq [[kind open] (durable-stores)]
    (testing (str kind)
      (store/write-entry! (open) k nil {:n 1})
      (store/write-entry! (open) k 1 {:n 2})
      (let [reopened (open)]
        (is (= {:ledger/entry {:n 2} :ledger/revision 2} (store/read-entry reopened k)))
        (is (= {:ledger/revision 3} (store/write-entry! reopened k 2 {:n 3})))))))

(deftest ^{:stratum 2} test-a-durable-store-never-reads-a-write-that-failed
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given a write that fails once its record is in place → it and a reopened store read the earlier entry")
      (let [s (open)
            _ (store/write-entry! s k nil {:n 1})
            failed (with-redefs [durability/publish-bytes! (failing-placements 1)] (store/write-entry! s k 1 {:n 2}))]
        (is (= :anomalies.agent-environment/ledger-unavailable (reason failed)))
        (is (= {:ledger/entry {:n 1} :ledger/revision 1} (store/read-entry s k)))
        (is (= {:ledger/entry {:n 1} :ledger/revision 1} (store/read-entry (open) k)))))))

(deftest ^{:stratum 2} test-a-durable-store-whose-undo-failed-refuses-the-key-until-reopened
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given the write and its undo both failing → the key is refused, then readable once reopened")
      (let [s (open)
            _ (store/write-entry! s k nil {:n 1})
            failed (with-redefs [durability/publish-bytes! (failing-placements 2)
                                 durability/sync-ancestry! (constantly forcing-failed)]
                     (store/write-entry! s k 1 {:n 2}))]
        (is (some? (get-in failed [:anomaly/data :ledger/undo])))
        (is (= [:ledger/undo-failed :ledger/undo-failed :ledger/undo-failed]
               (mapv ledger-detail [(store/read-entry s k) (store/write-entry! s k 1 {:n 2}) (store/entries s)])))
        (is (= {:ledger/entry {:n 1} :ledger/revision 1} (store/read-entry (open) k)))))))

(deftest ^{:stratum 2} test-a-durable-store-answers-again-after-writes-that-placed-nothing
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given no file can be written, as on a full disk → the write is refused with nothing to undo, then the store answers")
      (let [s (open)
            _ (store/write-entry! s k nil {:n 1})
            failed (with-redefs [durability/publish-bytes! (constantly forcing-failed)] (store/write-entry! s k 1 {:n 2}))]
        (is (= [:anomalies.agent-environment/ledger-unavailable nil] [(reason failed) (get-in failed [:anomaly/data :ledger/undo])]))
        (is (= [{:ledger/key k :ledger/entry {:n 1} :ledger/revision 1}] (store/entries s)))
        (is (= {:ledger/revision 2} (store/write-entry! s k 1 {:n 2})))))))

(deftest ^{:stratum 2} test-a-durable-store-refuses-callers-queued-behind-a-failed-undo
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given a read, a write and a listing queued behind a write whose undo fails → each is refused")
      (let [s (open)
            _ (store/write-entry! s k nil {:n 1})
            placed (CountDownLatch. 1)
            resume (CountDownLatch. 1)
            arrived (CountDownLatch. 4)] ; the failing writer and the three queued callers
        (with-redefs [durability/publish-bytes! (placed-then-failing durability/publish-bytes! 2 (pausing placed resume))
                      durability/sync-ancestry! (constantly forcing-failed)
                      disk/with-lock (arriving disk/with-lock arrived)
                      disk/with-record-lock (arriving disk/with-record-lock arrived)]
          (let [writer (future (store/write-entry! s k 1 {:n 2}))
                _ (.await placed latch-timeout-ms TimeUnit/MILLISECONDS)
                queued [(future (store/read-entry s k)) (future (store/write-entry! s k 1 {:n 3})) (future (store/entries s))]]
            (is (arrived? arrived))
            (is (not-any? realized? queued))
            (.countDown resume)
            (is (some? (get-in (deref writer latch-timeout-ms nil) [:anomaly/data :ledger/undo])))
            (is (= [:ledger/undo-failed :ledger/undo-failed :ledger/undo-failed]
                   (mapv #(ledger-detail (deref % latch-timeout-ms nil)) queued)))))))))

(deftest ^{:stratum 2} test-a-durable-store-never-lists-a-first-write-that-failed
  (doseq [[kind open] (durable-stores)]
    (testing (str kind ": given a listing queued behind a key's first write, which fails → the listing has no row for it")
      (let [s (open)
            placed (CountDownLatch. 1)
            resume (CountDownLatch. 1)
            arrived (CountDownLatch. 2)] ; the writer and the lister
        (with-redefs [durability/publish-bytes! (placed-then-failing durability/publish-bytes! 1 (pausing placed resume))
                      disk/with-lock (arriving disk/with-lock arrived)
                      disk/with-record-lock (arriving disk/with-record-lock arrived)]
          (let [writer (future (store/write-entry! s k nil {:n 1}))
                _ (.await placed latch-timeout-ms TimeUnit/MILLISECONDS)
                lister (future (store/entries s))]
            (is (arrived? arrived))
            (is (not (realized? lister)))
            (.countDown resume)
            (is (= :anomalies.agent-environment/ledger-unavailable (reason (deref writer latch-timeout-ms nil))))
            (is (= [] (deref lister latch-timeout-ms nil)))))))))

(deftest ^{:stratum 2} test-invalid-inputs-are-refused-as-data
  (doseq [result [(sut/file-ledger "")
                  (sut/journal-ledger " ")
                  (sut/ledger-history nil k)
                  (sut/export-ledger! :not-a-store (export-path) never)
                  (sut/export-ledger! (sut/memory-ledger) (export-path) :not-a-fn)
                  (sut/restore-ledger! (sut/memory-ledger) "" never)
                  (sut/export-ledger-history! (temp-dir) 7)
                  (sut/restore-ledger-history! (temp-dir) (export-path) nil)]]
    (is (= [:invalid-input :anomalies.agent-environment/invalid-input]
           ((juxt :anomaly/type reason) result)))))

(deftest ^{:stratum 2} test-export-and-restore-place-entries-by-the-callers-check
  (let [file (export-path)]
    (testing "given a check that places every entry → it exports and restores"
      (is (= 1 (:ledger-export/count (sut/export-ledger! (holding {:n 1}) file never))))
      (is (= {:ledger-restore/written [k] :ledger-restore/unchanged []}
             (sut/restore-ledger! (sut/memory-ledger) file never))))
    (testing "given a restore whose check misplaces it → refused, nothing written"
      (let [target (sut/memory-ledger)]
        (is (= [:anomalies.agent-environment/ledger-export-invalid :ledger-export/misplaced-entry]
               ((juxt reason detail) (sut/restore-ledger! target file always))))
        (is (empty? (store/entries target)))))
    (testing "given an export whose check misplaces it → refused, no file"
      (let [refused (export-path)
            result (sut/export-ledger! (holding {:n 1}) refused always)]
        (is (= [:anomalies.agent-environment/ledger-unavailable :ledger/misplaced-entry]
               [(reason result) (get-in result [:anomaly/data :ledger/detail])]))
        (is (not (.exists (io/file refused))))))))

(deftest ^{:stratum 2} test-history-restore-places-entries-by-the-callers-check
  (let [source (temp-dir)
        file (export-path)]
    (store/write-entry! (sut/journal-ledger source) k nil {:n 1})
    (sut/export-ledger-history! source file)
    (is (= [:anomalies.agent-environment/ledger-export-invalid :ledger-export/misplaced-entry]
           ((juxt reason detail) (sut/restore-ledger-history! (temp-dir) file always))))
    (is (= {:ledger-history/written [k] :ledger-history/unchanged []}
           (sut/restore-ledger-history! (temp-dir) file never)))))
