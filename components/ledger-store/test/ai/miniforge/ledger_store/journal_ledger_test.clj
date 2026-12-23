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
(ns ai.miniforge.ledger-store.journal-ledger-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.chain :as chain]
   [ai.miniforge.ledger-store.chain-files :as chain-files]
   [ai.miniforge.ledger-store.codec :as codec]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.fixtures :refer [arrived? arriving failing-placements forcing-failed latch-timeout-ms pausing
                                               placed-then-failing restore-ledger-history!]]
   [ai.miniforge.ledger-store.interface :as env]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.nio.file Files OpenOption]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date]
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000c"])

(def ^{:stratum 0} sibling
  "Another task of `k`'s tenant and run."
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000d"])

(def ^{:stratum 0} revisions
  "Revisions each test chain is written to."
  3)

(def ^{:stratum 0} same-moment-entry
  "An entry the content hash cannot canonicalize: a Date and an Instant for one moment."
  {:entry/at #{(Date. 0) (Instant/ofEpochMilli 0)}})

(defn- ^{:stratum 0} entry-at [n] {:entry/state :state/provisioning :entry/generation n})

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "journal-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} refusal-detail
  [result]
  (select-keys (:anomaly/data result) [:ledger/detail :ledger/revision]))

(def ^{:stratum 0} unnameable-keys
  "Keys the content hash names apart from an equal key (1N from 1), or alike
   with an unequal one: an Instant with its Date, a float with a double, a
   keyword printed with a space with two keywords, an unpaired surrogate with `?`."
  [[1N] [(Date. 0)] [Instant/EPOCH] [(float 0.1)] [(keyword "a :b")] [(str (char 0xD800))]])

(defn- ^{:stratum 0} without-name [file-name files] (remove #(= file-name (.getName ^File %)) files))

(defn- ^{:stratum 0} chain-dir [dir key] (.getParentFile (chain-files/chain-file dir key 1)))

(defn- ^{:stratum 0} paused-listing
  "`real`, except that the first call once `paused?` is set opens `listed`
   after listing and waits for `resume`: a reader paused between reading
   the chain and keeping the head it verified."
  [real paused? ^CountDownLatch listed ^CountDownLatch resume dir key after]
  (let [result (real dir key after)]
    (when (compare-and-set! paused? true false)
      (.countDown listed)
      (.await resume latch-timeout-ms TimeUnit/MILLISECONDS))
    result))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} uncanonical-entries
  "Entries the content hash mishandles, the collapsible set first so a record follows it."
  [{:entry/set #{1 1.0}} same-moment-entry {:entry/at Instant/MAX}])

(def ^{:stratum 1} tip-tampering
  "Changes to a chain's last record that a fresh store still refuses, by shape or position."
  [[:ledger/entry [:not-a-map]]
   [:ledger/revision 5]
   [:ledger/key sibling]
   [:history/extra true]])

(defn- ^{:stratum 1} record-bytes [dir revision] (vec (Files/readAllBytes (.toPath (chain-files/chain-file dir k revision)))))

(defn- ^{:stratum 1} rewrite!
  "Replace `k`'s record at `revision` under `dir` with `f` of it, in place."
  [dir revision f]
  (let [file (chain-files/chain-file dir k revision)]
    (Files/write (.toPath file) ^bytes (codec/encode (f (disk/read-document file))) (into-array OpenOption []))))

(defn- ^{:stratum 1} written-chain
  "A fresh journal directory with `k` written once per entry, by default `revisions` times."
  ([] (written-chain (mapv entry-at (range 1 (inc revisions)))))
  ([entries]
   (let [dir (temp-dir)
         s (env/journal-ledger dir)]
     (doseq [[n entry] (map vector (iterate inc 1) entries)]
       (store/write-entry! s k (when (< 1 n) (dec n)) entry))
     dir)))

(deftest ^{:stratum 1} test-a-write-no-reader-would-accept-writes-nothing
  (let [dir (temp-dir)
        s (env/journal-ledger dir)]
    (is (= :anomalies.agent-environment/ledger-unavailable (reason (store/write-entry! s k nil {:entry/handle (Object.)}))))
    (is (= [:history/invalid-record (.getPath (chain-files/chain-file dir k 1))]
           ((juxt :ledger/detail :ledger/path) (:anomaly/data (store/write-entry! s k nil [:not-a-map])))))
    (is (nil? (get-in (store/write-entry! s k nil {:entry/handle (Object.)}) [:anomaly/data :ledger/undo])))
    (is (= [:encode :encode]
           (mapv #(get-in (store/write-entry! s k nil {:entry/handle %}) [:anomaly/data :ledger/operation])
                 [(Object.) ##NaN])))
    (is (= [] (env/ledger-history dir k)))))

(deftest ^{:stratum 1} test-a-read-returns-the-stored-entry-not-a-shared-object
  (let [at (Date. 0)
        s (env/journal-ledger (temp-dir))]
    (store/write-entry! s k nil {:entry/at at})
    (.setTime at 1000)
    (.setTime ^Date (get-in (store/read-entry s k) [:ledger/entry :entry/at]) 2000)
    (is (= (Date. 0) (get-in (store/read-entry s k) [:ledger/entry :entry/at])))))

(deftest ^{:stratum 1} test-a-key-whose-name-another-key-could-share-is-refused
  (doseq [store-at [env/file-ledger env/journal-ledger]
          bad-key unnameable-keys]
    (let [dir (temp-dir)
          s (store-at dir)]
      (is (= [:anomalies.agent-environment/invalid-input :ledger/unnameable-key]
             ((juxt reason (comp :ledger/detail :anomaly/data)) (store/write-entry! s bad-key nil (entry-at 1))))
          (str bad-key))
      (is (= :ledger/unnameable-key (:ledger/detail (:anomaly/data (store/read-entry s bad-key)))))
      (is (= :ledger/unnameable-key (:ledger/detail (:anomaly/data (env/ledger-history dir bad-key)))))
      (is (empty? (.list (io/file dir))))))
  (testing "given a key written with a Long → read with an equal Integer"
    (doseq [store-at [env/file-ledger env/journal-ledger]]
      (let [s (store-at (temp-dir))]
        (store/write-entry! s [1 "run" :task] nil (entry-at 1))
        (is (= (entry-at 1) (:ledger/entry (store/read-entry s [(int 1) "run" :task]))))))))

(deftest ^{:stratum 1} test-an-export-never-holds-a-first-append-that-failed
  (testing "given an export queued behind a key's first append, which fails → the export holds no chain, and restores"
    (let [dir (temp-dir)
          export (str (io/file (temp-dir) "export.edn"))
          placed (CountDownLatch. 1)
          resume (CountDownLatch. 1)
          arrived (CountDownLatch. 2)] ; the writer and the exporter
      (with-redefs [durability/publish-bytes! (placed-then-failing durability/publish-bytes! 1 (pausing placed resume))
                    disk/with-lock (arriving disk/with-lock arrived)]
        (let [writer (future (store/write-entry! (env/journal-ledger dir) k nil (entry-at 1)))
              _ (.await placed latch-timeout-ms TimeUnit/MILLISECONDS)
              exporter (future (env/export-ledger-history! dir export))]
          (is (arrived? arrived))
          (is (not (realized? exporter)))
          (.countDown resume)
          (is (= :anomalies.agent-environment/ledger-unavailable (reason (deref writer latch-timeout-ms nil))))
          (is (= [0 0] ((juxt :ledger-history/keys :ledger-history/records) (deref exporter latch-timeout-ms nil))))))
      (is (not (anomaly/anomaly? (restore-ledger-history! (temp-dir) export)))))))

(deftest ^{:stratum 1} test-a-chain-gone-after-a-store-read-it-is-refused
  (testing "given a key's whole chain deleted after the store wrote it → the key is refused, not read as never written"
    (let [dir (temp-dir)
          s (env/journal-ledger dir)]
      (store/write-entry! s k nil (entry-at 1))
      (run! io/delete-file (reverse (file-seq (chain-dir dir k))))
      (is (= :history/missing-record (:ledger/detail (refusal-detail (store/read-entry s k))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-entries-the-content-hash-mishandles-are-kept-as-written
  (let [dir (written-chain uncanonical-entries)]
    (is (= uncanonical-entries (mapv :ledger/entry (env/ledger-history dir k))))
    (is (= (peek uncanonical-entries) (:ledger/entry (store/read-entry (env/journal-ledger dir) k))))
    (testing "given the collapsible set cut to either element → its successor no longer links"
      (doseq [kept [#{1} #{1.0}]]
        (rewrite! dir 1 #(assoc % :ledger/entry {:entry/set kept}))
        (is (= {:ledger/detail :history/broken-chain :ledger/revision 2}
               (refusal-detail (store/read-entry (env/journal-ledger dir) k)))
            (str kept))))))

(deftest ^{:stratum 2} test-each-write-appends-a-record-and-keeps-the-earlier-ones
  (let [dir (temp-dir)
        s (env/journal-ledger dir)
        _ (store/write-entry! s k nil (entry-at 1))
        first-bytes (record-bytes dir 1)]
    (is (= {:ledger/revision 2} (store/write-entry! s k 1 (entry-at 2))))
    (is (= {:ledger/revision 3} (store/write-entry! s k 2 (entry-at 3))))
    (let [records (env/ledger-history dir k)]
      (is (= first-bytes (record-bytes dir 1)))
      (is (= [1 2 3] (mapv :ledger/revision records)))
      (is (= (mapv entry-at [1 2 3]) (mapv :ledger/entry records)))
      (is (= (cons nil (map :history/hash (butlast records))) (map :history/previous records))))))

(deftest ^{:stratum 2} test-a-write-naming-an-earlier-revision-is-refused-and-history-kept
  (let [dir (written-chain)
        s (env/journal-ledger dir)
        before (env/ledger-history dir k)]
    (is (= :anomalies.agent-environment/ledger-conflict (reason (store/write-entry! s k 1 (entry-at 9)))))
    (is (= :anomalies.agent-environment/ledger-conflict (reason (store/write-entry! s k nil (entry-at 9)))))
    (is (= before (env/ledger-history dir k)))))

(deftest ^{:stratum 2} test-a-fresh-store-reads-the-chain-head
  (let [dir (written-chain)
        restarted (env/journal-ledger dir)]
    (.mkdirs (io/file dir "no-records-yet"))
    (is (= {:ledger/entry (entry-at revisions) :ledger/revision revisions} (store/read-entry restarted k)))
    (is (= [{:ledger/key k :ledger/entry (entry-at revisions) :ledger/revision revisions}] (store/entries restarted)))))

(deftest ^{:stratum 2} test-a-rewritten-record-makes-the-key-unavailable
  (testing "given an entry changed → its successor no longer links to it"
    (let [dir (written-chain)]
      (rewrite! dir 2 #(assoc % :ledger/entry (entry-at 9)))
      (is (= {:ledger/detail :history/broken-chain :ledger/revision 3}
             (refusal-detail (store/read-entry (env/journal-ledger dir) k))))
      (is (= {:ledger/detail :history/broken-chain :ledger/revision 3} (refusal-detail (env/ledger-history dir k))))))
  (testing "given the last record changed → refused by its shape or position"
    (doseq [[field value] tip-tampering]
      (let [dir (written-chain)]
        (rewrite! dir revisions #(assoc % field value))
        (is (= {:ledger/detail :history/broken-chain :ledger/revision revisions}
               (refusal-detail (store/read-entry (env/journal-ledger dir) k)))
            (str field)))))
  (testing "given a record that is not one EDN value → the read's own refusal"
    (let [dir (written-chain)]
      (spit (chain-files/chain-file dir k 2) "1 2")
      (is (= :ledger/not-one-value (:ledger/detail (:anomaly/data (store/read-entry (env/journal-ledger dir) k))))))))

(deftest ^{:stratum 2} test-a-store-rechecks-the-chain-it-already-read
  (testing "given the last record rewritten after a store read it → refused, and nothing appends to it"
    (let [dir (written-chain)
          s (env/journal-ledger dir)]
      (store/read-entry s k)
      (rewrite! dir revisions #(assoc % :ledger/entry (entry-at 9)))
      (is (= {:ledger/detail :history/broken-chain :ledger/revision revisions} (refusal-detail (store/read-entry s k))))
      (is (= :anomalies.agent-environment/ledger-unavailable (reason (store/write-entry! s k revisions (entry-at 4)))))))
  (testing "given the last record made unreadable after a store read it → the read's own refusal"
    (let [dir (written-chain)
          s (env/journal-ledger dir)]
      (store/read-entry s k)
      (spit (chain-files/chain-file dir k revisions) "1 2")
      (is (= :ledger/not-one-value (:ledger/detail (:anomaly/data (store/read-entry s k)))))))
  (testing "given a key's whole chain deleted after a store read it → listing the ledger is refused, not short"
    (let [dir (written-chain)
          s (env/journal-ledger dir)]
      (store/read-entry s k)
      (run! io/delete-file (reverse (file-seq (chain-dir dir k))))
      (is (= :history/missing-record (:ledger/detail (:anomaly/data (store/entries s)))))))
  (testing "given an earlier record deleted after a store read the chain → the gap is named"
    (let [dir (written-chain)
          s (env/journal-ledger dir)]
      (store/read-entry s k)
      (io/delete-file (chain-files/chain-file dir k 2))
      (is (= {:ledger/detail :history/missing-record :ledger/revision 2} (refusal-detail (store/read-entry s k)))))))

(deftest ^{:stratum 2} test-an-entry-mutated-while-it-is-written-never-breaks-the-chain
  (let [dir (written-chain)
        s (env/journal-ledger dir)
        at (Date. 0)
        encode codec/encode
        encoded (atom 0)]
    (with-redefs [codec/encode #(do (when (= 2 (swap! encoded inc)) (.setTime at 1000)) (encode %))]
      (store/write-entry! s k revisions {:entry/at at}))
    (store/write-entry! s k (:ledger/revision (store/read-entry s k)) (entry-at 9))
    (is (= (entry-at 9) (:ledger/entry (store/read-entry (env/journal-ledger dir) k))))))

(deftest ^{:stratum 2} test-a-reader-paused-across-a-write-never-rolls-the-store-back
  (let [dir (written-chain)
        s (env/journal-ledger dir)
        listed (CountDownLatch. 1)
        resume (CountDownLatch. 1)
        arrived (CountDownLatch. 2) ; the paused reader and the writer
        real-listing chain-files/listing]
    (store/read-entry s k)
    (with-redefs [chain-files/listing (partial paused-listing real-listing (atom true) listed resume)
                  disk/with-lock (arriving disk/with-lock arrived)]
      (let [reader (future (store/read-entry s k))
            _ (.await listed latch-timeout-ms TimeUnit/MILLISECONDS)
            writer (future (store/write-entry! s k revisions (entry-at (inc revisions))))]
        (is (arrived? arrived))
        (is (not (realized? writer)))
        (.countDown resume)
        (deref reader latch-timeout-ms nil)
        (is (= {:ledger/revision (inc revisions)} (deref writer latch-timeout-ms nil)))))
    (io/delete-file (chain-files/chain-file dir k (inc revisions)))
    (is (= {:ledger/detail :history/missing-record :ledger/revision (inc revisions)} (refusal-detail (store/read-entry s k))))))

(deftest ^{:stratum 2} test-a-record-linked-but-not-forced-is-removed
  (testing "given the next record not forced → it is removed, and the next write appends at its revision"
    (let [dir (written-chain)
          s (env/journal-ledger dir)
          failed (with-redefs [durability/publish-bytes! (failing-placements 1)]
                   (store/write-entry! s k revisions (entry-at 9)))]
      (is (= [:anomalies.agent-environment/ledger-unavailable nil]
             [(reason failed) (get-in failed [:anomaly/data :ledger/undo])]))
      (is (not (.exists (chain-files/chain-file dir k (inc revisions)))))
      (is (= {:ledger/entry (entry-at revisions) :ledger/revision revisions} (store/read-entry s k)))
      (is (= {:ledger/revision (inc revisions)} (store/write-entry! s k revisions (entry-at 9))))
      (is (= (conj (mapv entry-at (range 1 (inc revisions))) (entry-at 9))
             (mapv :ledger/entry (env/ledger-history dir k)))))))

(deftest ^{:stratum 2} test-a-removal-not-forced-either-is-named
  (testing "given the removal not forced either → the refusal names it"
    (let [dir (written-chain)
          failed (with-redefs [durability/publish-bytes! (failing-placements 1)
                               durability/sync-ancestry! (constantly forcing-failed)]
                   (store/write-entry! (env/journal-ledger dir) k revisions (entry-at 9)))]
      (is (= :withdraw (get-in failed [:anomaly/data :ledger/undo :ledger/operation])))
      (is (= {:ledger/entry (entry-at revisions) :ledger/revision revisions}
             (store/read-entry (env/journal-ledger dir) k))))))

(deftest ^{:stratum 2} test-a-read-waits-for-a-write-to-finish-or-undo
  (let [dir (written-chain)
        s (env/journal-ledger dir)
        export (str (io/file (temp-dir) "export.edn"))
        placed (CountDownLatch. 1)
        resume (CountDownLatch. 1)
        arrived (CountDownLatch. 5) ; the writer and the four readers
        pause (pausing placed resume)]
    (with-redefs [durability/publish-bytes! (placed-then-failing durability/publish-bytes! 1 pause)
                  disk/with-lock (arriving disk/with-lock arrived)]
      (let [writer (future (store/write-entry! s k revisions (entry-at 9)))
            _ (.await placed latch-timeout-ms TimeUnit/MILLISECONDS)
            reads [(future (store/read-entry (env/journal-ledger dir) k))
                   (future (env/ledger-history dir k))
                   (future (store/entries (env/journal-ledger dir)))
                   (future (env/export-ledger-history! dir export))]]
        (is (arrived? arrived))
        (is (not-any? realized? reads))
        (.countDown resume)
        (is (= :anomalies.agent-environment/ledger-unavailable (reason (deref writer latch-timeout-ms nil))))
        (let [[entry history listing exported] (mapv #(deref % latch-timeout-ms nil) reads)]
          (is (= {:ledger/entry (entry-at revisions) :ledger/revision revisions} entry))
          (is (= revisions (count history)))
          (is (= [revisions] (mapv :ledger/revision listing)))
          (is (= revisions (:ledger-history/records exported))))))))

(deftest ^{:stratum 2} test-a-failed-write-never-removes-a-record-it-did-not-place
  (let [dir (written-chain)
        later (inc revisions)
        _ (store/write-entry! (env/journal-ledger dir) k revisions (entry-at later))
        listed disk/record-files
        refused (with-redefs [disk/record-files (comp (partial without-name (chain/record-name later)) listed)]
                  (store/write-entry! (env/journal-ledger dir) k revisions (entry-at 9)))]
    (is (= :anomalies.agent-environment/ledger-unavailable (reason refused)))
    (is (= {:ledger/entry (entry-at later) :ledger/revision later} (store/read-entry (env/journal-ledger dir) k)))))

(deftest ^{:stratum 2} test-a-record-a-listing-misses-is-read-by-name
  (let [dir (written-chain)
        listed disk/record-files]
    (with-redefs [disk/record-files (comp (partial without-name (chain/record-name 2)) listed)]
      (is (= {:ledger/entry (entry-at revisions) :ledger/revision revisions} (store/read-entry (env/journal-ledger dir) k))))))

(deftest ^{:stratum 2} test-a-chain-copied-under-another-key-is-refused
  (let [dir (written-chain)
        to (chain-dir dir sibling)]
    (.mkdirs to)
    (doseq [file (.listFiles (chain-dir dir k))]
      (io/copy file (io/file to (.getName file))))
    (is (= {:ledger/detail :history/broken-chain :ledger/revision 1}
           (refusal-detail (store/read-entry (env/journal-ledger dir) sibling))))
    (is (= :history/misplaced-chain (:ledger/detail (:anomaly/data (store/entries (env/journal-ledger dir))))))))

(deftest ^{:stratum 2} test-a-published-record-is-never-replaced
  (let [dir (written-chain)
        before (record-bytes dir 1)]
    (is (= :anomalies.agent-environment/ledger-unavailable
           (reason (disk/publish-new! (chain-files/chain-file dir k 1) {:ledger/entry {}}))))
    (is (= before (record-bytes dir 1)))))

(deftest ^{:stratum 2} test-a-missing-record-makes-the-key-unavailable
  (testing "given a record deleted from the middle → the gap is named"
    (let [dir (written-chain)]
      (io/delete-file (chain-files/chain-file dir k 2))
      (is (= {:ledger/detail :history/missing-record :ledger/revision 2}
             (refusal-detail (store/read-entry (env/journal-ledger dir) k))))))
  (testing "given a record name far past the chain → the first gap, without reading up to the name"
    (let [dir (written-chain)]
      (spit (io/file (chain-dir dir k) (chain/record-name 999999999999)) "{}")
      (is (= {:ledger/detail :history/missing-record :ledger/revision (inc revisions)}
             (refusal-detail (deref (future (store/read-entry (env/journal-ledger dir) k)) latch-timeout-ms nil))))))
  (testing "given the last record deleted after a store read it → the store sees the chain shrink"
    (let [dir (written-chain)
          s (env/journal-ledger dir)]
      (store/read-entry s k)
      (io/delete-file (chain-files/chain-file dir k revisions))
      (is (= {:ledger/detail :history/missing-record :ledger/revision revisions} (refusal-detail (store/read-entry s k))))
      (is (= :anomalies.agent-environment/ledger-unavailable (reason (store/write-entry! s k revisions (entry-at 9))))))))

(deftest ^{:stratum 2} test-a-refused-record-is-named-by-its-file
  (doseq [[why damage! refused] [["deleted" #(io/delete-file (chain-files/chain-file % k 2)) 2]
                                 ["changed" #(rewrite! % 2 (fn [record] (assoc record :ledger/entry (entry-at 9)))) 3]]]
    (testing (str "given a record " why " → the path of the one that no longer fits")
      (let [dir (written-chain)]
        (damage! dir)
        (is (= (repeat 2 (.getPath (chain-files/chain-file dir k refused)))
               (mapv (comp :ledger/path :anomaly/data)
                     [(store/read-entry (env/journal-ledger dir) k) (env/ledger-history dir k)])))))))

(deftest ^{:stratum 2} test-a-file-that-is-not-a-record-is-refused
  (let [dir (written-chain)]
    (spit (io/file (chain-dir dir k) "notes.edn") "{}")
    (is (= :history/stray-file (:ledger/detail (:anomaly/data (store/read-entry (env/journal-ledger dir) k)))))))

(deftest ^{:stratum 2} test-a-store-directory-entry-that-is-not-a-chain-is-refused-not-skipped
  (doseq [make! [#(spit (io/file % "notes") "") #(Files/createSymbolicLink (.toPath (io/file % "gone")) (.toPath (io/file % "nowhere")) (into-array FileAttribute []))]]
    (let [dir (written-chain)]
      (make! dir)
      (is (= :history/stray-file (:ledger/detail (:anomaly/data (store/entries (env/journal-ledger dir)))))))))

(deftest ^{:stratum 2} test-a-first-record-without-a-usable-key-is-refused-not-skipped
  (testing "given a first record that is nil → refused"
    (let [dir (written-chain)]
      (spit (chain-files/chain-file dir k 1) "nil")
      (is (= :history/broken-chain (:ledger/detail (:anomaly/data (store/entries (env/journal-ledger dir))))))))
  (testing "given a first record whose key the content hash cannot name → refused, not thrown"
    (doseq [bad-key [[(:entry/at same-moment-entry)] [Instant/MAX]]]
      (let [dir (written-chain)]
        (rewrite! dir 1 #(assoc % :ledger/key bad-key))
        (is (= :history/broken-chain (:ledger/detail (:anomaly/data (store/entries (env/journal-ledger dir)))))
            (str bad-key))))))

(deftest ^{:stratum 2} test-journal-write-probe-keeps-bounded-sidecar-out-of-history
  (let [dir (written-chain)
        journal (env/journal-ledger dir)
        before (store/entries journal)
        history (env/ledger-history dir k)]
    (is (true? (store/probe-pinned! journal)))
    (is (true? (store/probe-pinned! journal)))
    (is (= before (store/entries (env/journal-ledger dir))))
    (is (= history (env/ledger-history dir k)))))

(deftest ^{:stratum 2} test-journal-listing-tolerates-a-stage-renamed-after-listing
  (let [dir (written-chain)
        journal (env/journal-ledger dir)
        before (store/entries journal)
        stage (io/file dir ".lease-ledger-stage-fixture.tmp")
        target (io/file dir ".lease-ledger-probe")
        list! disk/directory-entries]
    (spit stage "staging")
    (with-redefs [disk/directory-entries (fn [directory]
                                           (let [entries (list! directory)]
                                             (when (= (io/file dir) directory) (.renameTo stage target))
                                             entries))]
      (is (= before (store/entries journal))))))
