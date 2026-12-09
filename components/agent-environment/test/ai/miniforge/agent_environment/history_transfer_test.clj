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
(ns ai.miniforge.agent-environment.history-transfer-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.agent-environment.ledger.chain-files :as chain-files]
   [ai.miniforge.agent-environment.ledger.codec :as codec]
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.ledger.history-transfer :as history-transfer]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.charset StandardCharsets]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "history-transfer-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} refused-at
  "The detail, key and revision a restore refusal names."
  [result]
  ((juxt :ledger-export/detail :ledger/key :ledger/revision) (:anomaly/data result)))

(def ^{:stratum 0} keys-in-export-order
  "Two keys in the order an export lists their chains."
  (vec (sort-by disk/key-name [[:tenant-a :run :task] [:tenant-b :run :task]])))

(def ^{:stratum 0} revisions-per-key 3)

(defn- ^{:stratum 0} keyed-entry
  "Revision `n`'s entry for key `k`, whose request names `k`."
  [[tenant run task] n]
  {:entry/request {:environment/tenant-id tenant :environment/run-id run :environment/task-id task}
   :entry/count n})

(defn- ^{:stratum 0} rewritten! [file f] (disk/write-document! (io/file file) (f (disk/read-document (io/file file)))))

(defn- ^{:stratum 0} redigested [doc] (assoc doc :ledger-history/digest (history-transfer/digest-of (:ledger-history/chains doc))))

(defn- ^{:stratum 0} first-chain-texts
  "The export with its first chain's record texts changed by `f`."
  [f doc] (update-in doc [:ledger-history/chains 0 :history/records] f))

(defn- ^{:stratum 0} second-dropped [[one _ & more]] (into [one] more))

(defn- ^{:stratum 0} first-count-changed [[one & more]]
  (into [(str/replace-first one ":entry/count 0" ":entry/count 9")] more))

(defn- ^{:stratum 0} last-count-changed
  [texts]
  (conj (pop texts) (str/replace-first (peek texts) ":entry/count" ":entry/count 9 :entry/was")))

(defn- ^{:stratum 0} first-garbled [[_ & more]] (into ["{:ledger/key"] more))

(defn- ^{:stratum 0} first-emptied [[_ & more]] (into ["{}"] more))

(defn- ^{:stratum 0} filed-under
  "The export with its first chain filed under key `k`."
  [k doc] (assoc-in doc [:ledger-history/chains 0 :ledger/key] k))

(defn- ^{:stratum 0} chains-doubled [doc] (update doc :ledger-history/chains #(into % %)))

(defn- ^{:stratum 0} later-format [doc] (update doc :ledger-history/format inc))

(defn- ^{:stratum 0} digest-dropped [doc] (dissoc doc :ledger-history/digest))

(defn- ^{:stratum 0} with-escaped-surrogate
  "Export `text` with an escaped unpaired surrogate, which no UTF-8 holds, in its first entry."
  [text]
  (str/replace-first text ":ledger/entry {" ":ledger/entry {:x \\\"\\uD800\\\" "))

(defn- ^{:stratum 0} newest-count-rewritten!
  "Rewrite a chain's newest record `file` in place with another count."
  [file]
  (spit file (str/replace-first (slurp file) ":entry/count 2" ":entry/count 7")))

(defn- ^{:stratum 0} lock-blocked!
  "A directory put where `k`'s lock file belongs under `dir`, so the lock cannot be taken."
  [dir k]
  (doto (io/file dir (str (disk/key-name k) disk/lock-suffix)) .mkdirs))

(defn- ^{:stratum 0} linked-then-refused
  "`publish`, reporting each file it places unconfirmed, as a sync failing after the link."
  [publish]
  (fn [file bytes place!]
    (publish file bytes place!)
    faults/down))

(def ^{:stratum 0} unnameable-key
  "A key the content hash cannot name a directory for."
  [Instant/MAX :run :task])

(def ^{:stratum 0} stray-name
  "A file a journal directory does not hold, such as a file ledger's record."
  "stray-record.edn")

(def ^{:stratum 0} one-moment-keys
  "Two unequal keys the content hash names alike: a Date and an Instant for one moment."
  [[(Date. 0) :run :task] [Instant/EPOCH :run :task]])

(def ^{:stratum 0} third-key [:tenant-c :run :task])

(def ^{:stratum 0} equal-keys
  "Two equal keys the content hash names apart."
  [[1 :run :task] [1N :run :task]])

(defn- ^{:stratum 0} one-record-chain
  "`k`'s chain of one record, its entry nil, as an export holds it."
  [k]
  (let [record {:ledger/key k :ledger/revision 1 :ledger/entry nil :history/previous nil}]
    {:ledger/key k :history/records [(String. ^bytes (codec/encode record) StandardCharsets/UTF_8)]}))

(defn- ^{:stratum 0} appending-first
  "`with-lock`, running `append!` before its first lock, as a writer racing restore."
  [with-lock append!]
  (let [appended? (atom false)]
    (fn [dir k thunk]
      (when (compare-and-set! appended? false true) (append!))
      (with-lock dir k thunk))))

(defn- ^{:stratum 0} journal-world
  "A world over a counted fake provider with a journal ledger under `dir`."
  [dir]
  (let [calls (atom {})]
    (assoc (fx/world (faults/counting (env/fake-provider) calls (atom {})) :isolation/shared-kernel (env/journal-ledger dir))
           :calls calls)))

(defn- ^{:stratum 0} hand-made-export!
  "Write to `file` a digested export of `chains`, as no journal could."
  [file chains]
  (disk/write-document! (io/file file) {:ledger-history/format history-transfer/history-format
                                          :ledger-history/chains chains
                                          :ledger-history/digest (history-transfer/digest-of chains)}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} first-key (first keys-in-export-order))

(def ^{:stratum 1} second-key (second keys-in-export-order))

(defn- ^{:stratum 1} write-revisions!
  "Write revisions `from` up to `to` of key `k` to journal store `s`."
  [s k from to]
  (doseq [n (range from to)]
    (store/write-entry! s k (when (pos? n) n) (keyed-entry k n))))

(defn- ^{:stratum 1} journal-holding
  "A fresh journal directory holding `revisions-per-key` revisions of each key."
  []
  (let [dir (temp-dir)
        s (env/journal-ledger dir)]
    (doseq [k keys-in-export-order
            n (range revisions-per-key)]
      (store/write-entry! s k (when (pos? n) n) (keyed-entry k n)))
    dir))

(defn- ^{:stratum 1} histories
  "Every key's verified history in the journal under `dir`."
  [dir]
  (into {} (map (juxt identity (partial env/ledger-history dir))) keys-in-export-order))

(defn- ^{:stratum 1} tip-file
  "The newest record file of `k`'s chain under `dir`."
  [dir k]
  (chain-files/chain-file dir k revisions-per-key))

(defn- ^{:stratum 1} export-path [] (str (io/file (temp-dir) "history-export.edn")))

(defn- ^{:stratum 1} untrusted-exports
  "Each edit restore refuses, and the detail, key and revision it names; chains `k1`'s then `k2`'s."
  [k1 k2]
  [[[:history/missing-record k1 2] (partial first-chain-texts second-dropped)]
   [[:history/broken-chain k1 2] (partial first-chain-texts first-count-changed)]
   [[:ledger-export/digest-mismatch nil nil] (partial first-chain-texts last-count-changed)]
   [[:history/invalid-record k1 1] (partial first-chain-texts first-garbled)]
   [[:history/invalid-record k1 1] (partial first-chain-texts first-emptied)]
   [[:history/broken-chain k2 1] (partial filed-under k2)]
   [[:ledger-export/duplicate-key nil nil] (comp redigested chains-doubled)]
   [[:ledger-export/unsupported-format nil nil] later-format]
   [[:ledger-export/malformed nil nil] digest-dropped]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-restored-history-holds-the-same-chains
  (let [source (journal-holding)
        file (export-path)
        target (temp-dir)
        exported (env/export-ledger-history! source file)]
    (is (= [(count keys-in-export-order) (* (count keys-in-export-order) revisions-per-key)]
           ((juxt :ledger-history/keys :ledger-history/records) exported)))
    (is (= {:ledger-history/written keys-in-export-order :ledger-history/unchanged []}
           (env/restore-ledger-history! target file)))
    (is (= (histories source) (histories target)))
    (testing "given the restored journal exported → the same digest"
      (is (= (:ledger-history/digest exported)
             (:ledger-history/digest (env/export-ledger-history! target (export-path))))))
    (testing "given the same export restored again → every chain unchanged"
      (is (= {:ledger-history/written [] :ledger-history/unchanged keys-in-export-order}
             (env/restore-ledger-history! target file))))))

(deftest ^{:stratum 2} test-a-controller-over-a-restored-history-serves-the-same-lease
  (let [source (temp-dir)
        w (journal-world source)
        req (fx/request w (:a w))
        acquired (fx/acquire w (:a w) req)
        lease (:environment/lease acquired)
        file (export-path)
        target (temp-dir)]
    (env/export-ledger-history! source file)
    (env/restore-ledger-history! target file)
    (let [c (faults/controller-over w (env/journal-ledger target))]
      (is (zero? (:exec/exit (env/exec! c (:a w) lease fx/probe-command))))
      (is (= :anomalies.agent-environment/forged-tenant (reason (env/exec! c (:b w) lease fx/probe-command))))
      (is (= acquired (faults/reacquire w c req)))
      (is (= 1 (:provision! @(:calls w)))))))

(deftest ^{:stratum 2} test-a-restore-appends-only-the-records-the-destination-lacks
  (let [source (journal-holding)
        target (temp-dir)
        earlier (export-path)
        later (export-path)]
    (env/export-ledger-history! source earlier)
    (env/restore-ledger-history! target earlier)
    (write-revisions! (env/journal-ledger source) first-key revisions-per-key (* 2 revisions-per-key))
    (env/export-ledger-history! source later)
    (is (= {:ledger-history/written [first-key] :ledger-history/unchanged [second-key]}
           (env/restore-ledger-history! target later)))
    (is (= (histories source) (histories target)))
    (testing "given the live journal's newest record deleted → restoring the export puts it back"
      (let [before (histories source)]
        (io/delete-file (chain-files/chain-file source second-key revisions-per-key))
        (is (= {:ledger-history/written [second-key] :ledger-history/unchanged [first-key]}
               (env/restore-ledger-history! source later)))
        (is (= before (histories source)))))))

(deftest ^{:stratum 2} test-a-destination-holding-other-records-is-a-conflict
  (let [source (journal-holding)
        file (export-path)]
    (env/export-ledger-history! source file)
    (testing "given another entry at revision 1 → a conflict there, and nothing written"
      (let [target (temp-dir)]
        (store/write-entry! (env/journal-ledger target) first-key nil {:entry/count -1})
        (let [result (env/restore-ledger-history! target file)]
          (is (= :anomalies.agent-environment/ledger-restore-conflict (reason result)))
          (is (= [{:ledger/key first-key :ledger/revision 1}] (get-in result [:anomaly/data :ledger-history/conflicts]))))
        (is (= [first-key] (chain-files/chain-keys target)))))
    (testing "given more records than the export → a conflict past its last"
      (let [target (journal-holding)]
        (write-revisions! (env/journal-ledger target) second-key revisions-per-key (inc revisions-per-key))
        (is (= [{:ledger/key second-key :ledger/revision (inc revisions-per-key)}]
               (get-in (env/restore-ledger-history! target file) [:anomaly/data :ledger-history/conflicts])))))
    (testing "given the live journal's newest record rewritten → the export exposes it"
      (newest-count-rewritten! (tip-file source first-key))
      (is (= [{:ledger/key first-key :ledger/revision revisions-per-key}]
             (get-in (env/restore-ledger-history! source file) [:anomaly/data :ledger-history/conflicts]))))))

(deftest ^{:stratum 2} test-an-export-it-cannot-trust-writes-nothing
  (let [source (journal-holding)]
    (doseq [[expected edit] (untrusted-exports first-key second-key)]
      (testing (str "given an export refused as " expected " → nothing written")
        (let [file (export-path)
              target (temp-dir)]
          (env/export-ledger-history! source file)
          (rewritten! file edit)
          (let [result (env/restore-ledger-history! target file)]
            (is (= :anomalies.agent-environment/ledger-export-invalid (reason result)))
            (is (= expected (refused-at result))))
          (is (empty? (chain-files/chain-keys target))))))
    (testing "given an escaped string with no UTF-8 form in a record → that record does not read"
      (let [file (export-path)]
        (env/export-ledger-history! source file)
        (spit file (with-escaped-surrogate (slurp file)))
        (is (= [:history/invalid-record first-key 1] (refused-at (env/restore-ledger-history! (temp-dir) file))))))
    (testing "given a missing file → unreadable"
      (is (= [:ledger-export/unreadable nil nil] (refused-at (env/restore-ledger-history! (temp-dir) (export-path))))))))

(deftest ^{:stratum 2} test-an-entry-filed-under-another-key-exports-but-does-not-restore
  (let [source (temp-dir)
        file (export-path)]
    (store/write-entry! (env/journal-ledger source) first-key nil (keyed-entry second-key 0))
    (is (= 1 (:ledger-history/records (env/export-ledger-history! source file))))
    (is (= [:ledger-export/misplaced-entry first-key 1] (refused-at (env/restore-ledger-history! (temp-dir) file))))))

(deftest ^{:stratum 2} test-a-chain-that-does-not-verify-is-not-exported
  (let [source (journal-holding)
        file (export-path)]
    (io/delete-file (chain-files/chain-file source first-key 2))
    (let [result (env/export-ledger-history! source file)]
      (is (= [:anomalies.agent-environment/ledger-unavailable :history/missing-record 2]
             [(reason result) (get-in result [:anomaly/data :ledger/detail]) (get-in result [:anomaly/data :ledger/revision])])))
    (is (not (.exists (io/file file))))))

(deftest ^{:stratum 2} test-a-restore-a-write-interrupts-finishes-when-run-again
  (let [source (journal-holding)
        file (export-path)
        target (temp-dir)
        blocker (lock-blocked! target second-key)]
    (env/export-ledger-history! source file)
    (let [interrupted (env/restore-ledger-history! target file)]
      (is (= :anomalies.agent-environment/ledger-unavailable (reason interrupted)))
      (is (= [first-key] (get-in interrupted [:anomaly/data :ledger-history/written]))))
    (io/delete-file blocker)
    (is (= {:ledger-history/written [second-key] :ledger-history/unchanged [first-key]}
           (env/restore-ledger-history! target file)))
    (is (= (histories source) (histories target)))))

(deftest ^{:stratum 2} test-records-a-failed-restore-left-are-confirmed-before-they-are-reported
  (let [source (journal-holding)
        file (export-path)
        target (temp-dir)
        publish durability/publish-bytes!]
    (env/export-ledger-history! source file)
    (with-redefs [durability/publish-bytes! (linked-then-refused publish)]
      (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/restore-ledger-history! target file)))))
    (is (.exists (chain-files/chain-file target first-key 1)) "the record stays linked")
    (testing "given its sync still failing → the rerun is refused, not reported restored"
      (with-redefs [durability/confirm! (constantly faults/down)]
        (is (= :anomalies.agent-environment/ledger-unavailable (reason (env/restore-ledger-history! target file))))))
    (testing "given the sync working again → the rerun confirms it and finishes"
      (is (= {:ledger-history/written keys-in-export-order :ledger-history/unchanged []}
             (env/restore-ledger-history! target file)))
      (is (= (histories source) (histories target))))))

(deftest ^{:stratum 2} test-a-destination-holding-a-stray-file-is-refused-before-any-write
  (let [source (journal-holding)
        file (export-path)
        target (temp-dir)]
    (env/export-ledger-history! source file)
    (spit (io/file target stray-name) "{}")
    (let [result (env/restore-ledger-history! target file)]
      (is (= [:anomalies.agent-environment/ledger-unavailable :history/stray-file]
             [(reason result) (get-in result [:anomaly/data :ledger/detail])])))
    (is (not (.exists (io/file target (disk/key-name first-key)))))))

(deftest ^{:stratum 2} test-chains-no-journal-could-hold-are-refused-before-any-write
  (let [[recorded filed] equal-keys]
    (doseq [[expected chains] [[[:history/broken-chain unnameable-key 1] [(one-record-chain unnameable-key)]]
                               [[:history/misplaced-chain filed 1] [(assoc (one-record-chain recorded) :ledger/key filed)]]
                               [[:ledger-export/duplicate-key nil nil] (mapv one-record-chain one-moment-keys)]
                               [[:ledger-export/duplicate-key nil nil] (mapv one-record-chain equal-keys)]]]
      (let [file (export-path)
            target (temp-dir)]
        (hand-made-export! file chains)
        (is (= expected (refused-at (env/restore-ledger-history! target file))))
        (is (empty? (chain-files/chain-keys target)))))))

(deftest ^{:stratum 2} test-a-record-appended-after-planning-is-a-conflict
  (let [source (journal-holding)
        target (journal-holding)
        file (export-path)
        with-lock disk/with-lock
        append! #(write-revisions! (env/journal-ledger target) first-key revisions-per-key (inc revisions-per-key))]
    (env/export-ledger-history! source file)
    (let [result (with-redefs [disk/with-lock (appending-first with-lock append!)]
                   (env/restore-ledger-history! target file))]
      (is (= :anomalies.agent-environment/ledger-restore-conflict (reason result)))
      (is (= [{:ledger/key first-key :ledger/revision (inc revisions-per-key)}]
             (get-in result [:anomaly/data :ledger-history/conflicts]))))))

(deftest ^{:stratum 2} test-a-destination-chain-the-export-lacks-is-verified-before-any-write
  (let [source (journal-holding)
        file (export-path)
        target (temp-dir)]
    (env/export-ledger-history! source file)
    (write-revisions! (env/journal-ledger target) third-key 0 revisions-per-key)
    (io/delete-file (chain-files/chain-file target third-key 2))
    (let [{data :anomaly/data :as result} (env/restore-ledger-history! target file)]
      (is (= [:anomalies.agent-environment/ledger-unavailable :history/missing-record third-key 2]
             [(reason result) (:ledger/detail data) (:ledger/key data) (:ledger/revision data)])))
    (is (not (.exists (io/file target (disk/key-name first-key)))))))

(deftest ^{:stratum 2} test-an-equal-key-the-destination-names-apart-is-a-conflict
  (let [[exported held] equal-keys
        file (export-path)
        target (temp-dir)]
    (hand-made-export! file [(one-record-chain exported)])
    (store/write-entry! (env/journal-ledger target) held nil nil)
    (is (= [{:ledger/key exported :ledger/revision 1}]
           (get-in (env/restore-ledger-history! target file) [:anomaly/data :ledger-history/conflicts])))
    (is (not (.exists (io/file target (chain-files/name-of exported)))))))
