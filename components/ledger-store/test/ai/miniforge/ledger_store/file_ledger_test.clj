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
(ns ai.miniforge.ledger-store.file-ledger-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.fixtures :refer [arrived? arriving failing-placements forcing-failed latch-timeout-ms pausing
                                               placed-then-failing]]
   [ai.miniforge.ledger-store.interface :as env]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io IOException]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date]
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} k
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000c"])

(def ^{:stratum 0} expires-at
  "Nanosecond precision, so a codec that drops any of it fails the round trip."
  (Instant/parse "2026-11-14T00:00:00.123456789Z"))

(def ^{:stratum 0} unavailable :anomalies.agent-environment/ledger-unavailable)

(defn- ^{:stratum 0} malformed-at
  "`bytes` with the first byte of ASCII `marker` replaced by a lone UTF-8
   lead byte, which no decoder may accept."
  ^bytes [^bytes bytes marker]
  (let [at (.indexOf (String. bytes "ISO-8859-1") ^String marker)
        copy (aclone bytes)]
    (aset-byte copy at (unchecked-byte 0xC3))
    copy))

(defn- ^{:stratum 0} spit-bytes! [file ^bytes bytes] (Files/write (.toPath (io/file file)) bytes (into-array java.nio.file.OpenOption [])))

(defn- ^{:stratum 0} temp-dir
  []
  (str (.toFile (Files/createTempDirectory "ledger-test" (into-array FileAttribute [])))))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(def ^{:stratum 0} sibling
  "Another task of `k`'s tenant and run: a key printed with `*print-length*`
   1 would look the same as `k`."
  [#uuid "00000000-0000-0000-0000-00000000000a"
   #uuid "00000000-0000-0000-0000-00000000000b"
   #uuid "00000000-0000-0000-0000-00000000000d"])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-failure [ledger]
  (let [result (store/read-entry ledger k)]
    [(reason result) (get-in result [:anomaly/data :ledger/operation])]))

(def ^{:stratum 1} entry
  {:entry/state :state/provisioning
   :entry/generation 1
   :entry/request {:environment/expires-at expires-at :legacy/at (Date. 0)}})

(defn- ^{:stratum 1} written-dir
  "A fresh store directory holding `value` under `k` and under `sibling`."
  [value]
  (let [dir (temp-dir)]
    (store/write-entry! (env/file-ledger dir) k nil value)
    (store/write-entry! (env/file-ledger dir) sibling nil value)
    dir))

(deftest ^{:stratum 1} test-a-probe-answers-again-once-files-can-be-written
  (testing "given a probe while no file can be written → refused, then true on the same open store, which still lists"
    (let [s (env/file-ledger (temp-dir))
          probe-key [:fixture/write-probe]]
      (is (true? (store/probe-write! s probe-key)))
      (is (= unavailable (reason (with-redefs [durability/publish-bytes! (constantly forcing-failed)]
                                   (store/probe-write! s probe-key)))))
      (is (true? (store/probe-write! s probe-key)))
      (is (= [probe-key] (mapv :ledger/key (store/entries s)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-pinned-probe-is-not-a-lease-record
  (let [dir (temp-dir)
        ledger (env/file-ledger dir)
        _ (store/write-entry! ledger k nil entry)
        before (store/entries ledger)
        identity (store/store-identity! ledger true)]
    (is (= identity (store/store-identity! (env/file-ledger dir) false)))
    (is (true? (store/probe-pinned! ledger)))
    (spit (io/file dir ".lease-ledger-probe") "damaged probe")
    (is (= before (store/entries ledger)))
    (is (true? (store/probe-pinned! ledger)))
    (is (= before (store/entries ledger)))))

(deftest ^{:stratum 2} test-a-fresh-store-reads-what-an-earlier-one-wrote
  (let [dir (temp-dir)]
    (is (= {:ledger/revision 1} (store/write-entry! (env/file-ledger dir) k nil entry)))
    (let [restarted (env/file-ledger dir)]
      (is (= {:ledger/entry entry :ledger/revision 1} (store/read-entry restarted k)))
      (is (= [{:ledger/key k :ledger/entry entry :ledger/revision 1}] (store/entries restarted))))))

(deftest ^{:stratum 2} test-a-replaced-record-not-forced-is-undone
  (let [later (assoc entry :entry/generation 2)]
    (testing "given a record replaced and then not forced → the earlier record is read, at its revision"
      (let [dir (temp-dir)
            s (env/file-ledger dir)
            _ (store/write-entry! s k nil entry)
            failed (with-redefs [durability/publish-bytes! (failing-placements 1)] (store/write-entry! s k 1 later))]
        (is (= [unavailable nil] [(reason failed) (get-in failed [:anomaly/data :ledger/undo])]))
        (is (= {:ledger/entry entry :ledger/revision 1} (store/read-entry (env/file-ledger dir) k)))
        (is (= {:ledger/revision 2} (store/write-entry! s k 1 later)))))))

(deftest ^{:stratum 2} test-a-first-record-not-forced-is-undone
  (testing "given a first record not forced → the key reads as absent"
    (let [dir (temp-dir)
          s (env/file-ledger dir)
          failed (with-redefs [durability/publish-bytes! (failing-placements 1)] (store/write-entry! s k nil entry))]
      (is (= unavailable (reason failed)))
      (is (= store/absent (store/read-entry (env/file-ledger dir) k)))
      (is (= [] (store/entries (env/file-ledger dir))))
      (is (= {:ledger/revision 1} (store/write-entry! s k nil entry))))))

(deftest ^{:stratum 2} test-an-undo-not-forced-either-is-named
  (let [later (assoc entry :entry/generation 2)]
    (testing "given the undo not forced either → the refusal names it, and the earlier record is read"
      (let [dir (temp-dir)
            s (env/file-ledger dir)
            _ (store/write-entry! s k nil entry)
            failed (with-redefs [durability/publish-bytes! (failing-placements 2)] (store/write-entry! s k 1 later))]
        (is (= unavailable (reason failed)))
        (is (= :write (get-in failed [:anomaly/data :ledger/undo :ledger/operation])))
        (is (= {:ledger/entry entry :ledger/revision 1} (store/read-entry (env/file-ledger dir) k)))))))

(deftest ^{:stratum 2} test-a-move-that-throws-after-replacing-the-record-is-undone
  (testing "given a move that replaces the record and then throws → the earlier record is read"
    (let [s (env/file-ledger (temp-dir))
          move @#'disk/move-into-place!
          thrown? (atom false)
          replacing-then-throwing (fn [tmp target]
                                    (let [moved (move tmp target)]
                                      (if (compare-and-set! thrown? false true) (throw (IOException. "lost reply")) moved)))
          _ (store/write-entry! s k nil entry)
          failed (with-redefs-fn {#'disk/move-into-place! replacing-then-throwing}
                   #(store/write-entry! s k 1 (assoc entry :entry/generation 2)))]
      (is (= [true unavailable] [@thrown? (reason failed)]))
      (is (= {:ledger/entry entry :ledger/revision 1} (store/read-entry s k))))))

(deftest ^{:stratum 2} test-a-read-waits-for-a-write-to-finish-or-undo
  (let [dir (temp-dir)
        s (env/file-ledger dir)
        placed (CountDownLatch. 1)
        resume (CountDownLatch. 1)
        arrived (CountDownLatch. 3) ; the writer, the reader and the lister
        pause (pausing placed resume)]
    (store/write-entry! s k nil entry)
    (with-redefs [durability/publish-bytes! (placed-then-failing durability/publish-bytes! 1 pause)
                  disk/with-lock (arriving disk/with-lock arrived)
                  disk/with-record-lock (arriving disk/with-record-lock arrived)]
      (let [writer (future (store/write-entry! s k 1 (assoc entry :entry/generation 2)))
            _ (.await placed latch-timeout-ms TimeUnit/MILLISECONDS)
            reader (future (store/read-entry (env/file-ledger dir) k))
            lister (future (store/entries (env/file-ledger dir)))]
        (is (arrived? arrived))
        (is (not-any? realized? [reader lister]))
        (.countDown resume)
        (is (= unavailable (reason (deref writer latch-timeout-ms nil))))
        (is (= {:ledger/entry entry :ledger/revision 1} (deref reader latch-timeout-ms nil)))
        (is (= [{:ledger/key k :ledger/entry entry :ledger/revision 1}] (deref lister latch-timeout-ms nil)))))))

(deftest ^{:stratum 2} test-a-write-naming-a-stale-revision-is-a-conflict
  (let [s (env/file-ledger (temp-dir))]
    (store/write-entry! s k nil entry)
    (is (= :anomalies.agent-environment/ledger-conflict (reason (store/write-entry! s k nil entry))))
    (is (= {:ledger/revision 2} (store/write-entry! s k 1 entry)))))

(deftest ^{:stratum 2} test-a-corrupt-record-makes-the-ledger-unavailable
  (let [dir (temp-dir)
        s (env/file-ledger dir)]
    (store/write-entry! s k nil entry)
    (doseq [document ["{" "{:not :a-record}" "nil" ""]]
      (spit (disk/record-file (io/file dir) k) document)
      (is (= [unavailable :decode] (read-failure s))))
    (is (= unavailable (reason (store/write-entry! s k 1 entry))))
    (is (= unavailable (reason (store/entries s))))))

(deftest ^{:stratum 2} test-distinguish-record-io-from-decoding
  (let [dir (temp-dir)
        ledger (env/file-ledger dir)
        identity (store/store-identity! ledger true)
        file (disk/record-file (io/file dir) k)]
    (is (= :file (:ledger/kind identity)))
    (is (= store/absent (store/read-entry ledger k)))
    (is (.mkdir file))
    (is (= [unavailable :read] (read-failure ledger)))
    (is (= identity (store/store-identity! ledger false)))))

(deftest ^{:stratum 2} test-a-directory-it-cannot-reach-is-unavailable-not-empty
  (let [blocker (io/file (temp-dir) "a-file")
        under-a-file (env/file-ledger (io/file blocker "ledger"))]
    (spit blocker "")
    (is (= unavailable (reason (store/write-entry! under-a-file k nil entry))))
    (is (= unavailable (reason (store/read-entry under-a-file k))))
    (is (= unavailable (reason (store/entries (env/file-ledger blocker)))))))

(deftest ^{:stratum 2} test-names-and-records-ignore-printer-settings
  (let [dir (temp-dir)
        noted (assoc entry :entry/note "a string")]
    (binding [*print-length* 1 *print-readably* false]
      (store/write-entry! (env/file-ledger dir) k nil noted)
      (store/write-entry! (env/file-ledger dir) sibling nil noted))
    (is (= 2 (count (store/entries (env/file-ledger dir)))))
    (is (= {:ledger/entry noted :ledger/revision 1} (store/read-entry (env/file-ledger dir) sibling)))))

(deftest ^{:stratum 2} test-text-that-is-not-lossless-utf-8-is-refused
  (testing "given a string with an unpaired surrogate → refused before anything is written"
    (let [s (env/file-ledger (temp-dir))]
      (is (= unavailable (reason (store/write-entry! s k nil (assoc entry :entry/note "\uD800")))))
      (is (= {:ledger/entry nil :ledger/revision nil} (store/read-entry s k)))))
  (testing "given malformed UTF-8 inside a stored string → unavailable, not a replacement character"
    (let [dir (temp-dir)
          s (env/file-ledger dir)
          file (disk/record-file (io/file dir) k)]
      (store/write-entry! s k nil (assoc entry :entry/note "abc"))
      (spit-bytes! file (malformed-at (Files/readAllBytes (.toPath file)) "abc"))
      (is (= [unavailable :decode] (read-failure s))))))

(deftest ^{:stratum 2} test-a-write-that-would-not-read-back-is-refused
  (doseq [[label unreadable] [["a Timestamp, read back as a Date" (assoc entry :entry/at (java.sql.Timestamp. 0))]
                              ["a value with no EDN form" (assoc entry :entry/file (io/file "x"))]
                              ["an entry that is not a map" [:not-a-map]]]]
    (testing (str "given " label " → refused, nothing written")
      (let [s (env/file-ledger (temp-dir))]
        (is (= unavailable (reason (store/write-entry! s k nil unreadable))))
        (is (= {:ledger/entry nil :ledger/revision nil} (store/read-entry s k)))))))

(deftest ^{:stratum 2} test-keys-that-print-alike-keep-separate-records
  (let [s (env/file-ledger (temp-dir))]
    (store/write-entry! s k nil entry)
    (is (= {:ledger/revision 1} (store/write-entry! s (mapv str k) nil entry)))
    (is (= 2 (count (store/entries s))))))

(deftest ^{:stratum 2} test-a-misplaced-or-trailing-record-is-corrupt
  (testing "given another key's record copied over this key's file → refused, not read as this key's"
    (let [dir (written-dir entry)]
      (io/copy (disk/record-file (io/file dir) sibling) (disk/record-file (io/file dir) k))
      (is (= [unavailable :decode] (read-failure (env/file-ledger dir))))))
  (doseq [trailing ["{:ledger/key []}" " :ai.miniforge.ledger-store.disk/eof"]]
    (testing (str "given " trailing " after the record → refused as trailing content")
      (let [dir (written-dir entry)]
        (spit (disk/record-file (io/file dir) k) trailing :append true)
        (is (= [unavailable :decode] (read-failure (env/file-ledger dir))))))))
