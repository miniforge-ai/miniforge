;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.directory-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.directory.files :as files]
   [ai.miniforge.audit-sink.entry :as entry]
   [ai.miniforge.audit-sink.interface :as sut]
   [ai.miniforge.audit-sink.interface.protocol :as protocol]
   [ai.miniforge.audit-sink.store :as store]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.nio.file Files OpenOption]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sink-id "directory")

(def ^{:stratum 0} stored-text "{:stored 1}")

(def ^{:stratum 0} other-text "{:stored 2}")

(def ^{:stratum 0} not-utf8
  "Bytes no UTF-8 text encodes to."
  (byte-array [-1 -2]))

(def ^{:stratum 0} appends-each
  "How many records each of two concurrent appenders appends."
  5)

(def ^{:stratum 0} append-wait-ms
  "How long to wait for each concurrent appender before counting it hung
   (one minute). Ten appends take well under a second."
  60000)

(def ^{:stratum 0} unavailable :anomalies.audit-sink/store-unavailable)

(def ^{:stratum 0} forcing-failed
  "What `durability/confirm!` returns when a file cannot be forced to
   stable storage."
  (anomaly/anomaly :unavailable "forcing failed" {}))

(def ^{:stratum 0} detection-faults
  "Each detection check, and the chain fault a directory sink reports for
   it."
  {:check/rewritten-middle-entry-detected :chain/unlinked
   :check/rewritten-last-entry-detected :chain/checkpoint-mismatch
   :check/deleted-newest-entries-detected :chain/missing})

(defn ^{:stratum 0} temp-root ^File []
  (.toFile (Files/createTempDirectory "audit-sink-directory" (into-array FileAttribute []))))

(defn ^{:stratum 0} delete-tree! [^File root]
  (doseq [^File file (reverse (file-seq root))]
    (.delete file)))

(defn ^{:stratum 0} rewrite-entry!
  "Replace entry `sequence` in `dir` with the entry the directory sink
   would write for `record`, linked to the entry before it."
  [dir sequence record]
  (let [previous (some-> (store/entry-text (sut/directory-entries dir) (dec sequence))
                         entry/text-receipt
                         :audit/digest)]
    (spit (files/entry-file dir sequence) (entry/encode sequence previous record))))

(defn ^{:stratum 0} delete-entry! [dir sequence]
  (.delete (files/entry-file dir sequence)))

(defn ^{:stratum 0} in-dir?
  "True when `file` sits directly in directory `dir`."
  [^File dir file]
  (= (.getCanonicalFile dir)
     (.getCanonicalFile (.getParentFile (.getAbsoluteFile (File. (str file)))))))

(defn ^{:stratum 0} open-sink
  "Sink `id` over the entries in `dir` and a file ledger in `ledger-dir`,
   opened as a fresh process would."
  [id dir ledger-dir]
  (sut/chained-sink (sut/directory-entries dir) (ledger-store/file-ledger ledger-dir) id))

(defn ^{:stratum 0} append-retrying!
  "Append `record` to `sink`, again after each lost race for the claim."
  [sink record]
  (loop []
    (let [receipt (protocol/append! sink record)]
      (if (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype receipt))
        (recur)
        receipt))))

(deftest ^{:stratum 0} a-directory-must-be-named-test
  (testing "given nil, a blank path or a number → invalid input"
    (doseq [dir [nil "" "  " 3]]
      (is (= :anomalies.audit-sink/invalid-directory (anomaly/subtype (sut/directory-entries dir)))
          (pr-str dir)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call-in-temp-root
  "`f` of a fresh directory, deleted with all it holds afterwards."
  [f]
  (let [root (temp-root)]
    (try
      (f root)
      (finally (delete-tree! root)))))

(defn ^{:stratum 1} directory-target
  "A conformance target over a fresh entry directory and file ledger
   under `root`."
  [^File root]
  (let [base (File. root (str (random-uuid)))
        dir (File. base "entries")]
    {:open (partial open-sink sink-id dir (File. base "ledger"))
     :rewrite! (partial rewrite-entry! dir)
     :delete! (partial delete-entry! dir)}))

(defn ^{:stratum 1} appender
  "A future appending `appends-each` records from `writer` through its own
   sink over `dir` and `ledger-dir`."
  [dir ledger-dir writer]
  (future
    (let [sink (open-sink sink-id dir ledger-dir)]
      (mapv #(append-retrying! sink {:writer writer :n %}) (range appends-each)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-entry-is-stored-once-and-never-replaced-test
  (testing "given an entry stored while no file can be written, and one another append links first → each is taken, its text stays and no temporary file is left"
    (call-in-temp-root
     (fn [^File root]
       (let [entries (sut/directory-entries root)
             write! durability/write-new-text!
             lose-race! (fn [file text]
                          (spit (files/entry-file root 2) stored-text)
                          (write! file text))]
         (is (true? (store/store-new! entries 1 stored-text)))
         (doseq [[sequence write-new!] {1 (constantly forcing-failed) 2 lose-race!}]
           (with-redefs [durability/write-new-text! write-new!]
             (is (= :anomalies.audit-sink/sequence-taken
                    (anomaly/subtype (store/store-new! entries sequence other-text)))))
           (is (= stored-text (store/entry-text entries sequence))))
         (is (= #{"1.edn" "2.edn"} (set (.list root)))))))))

(deftest ^{:stratum 2} an-entry-counts-as-stored-only-once-forced-test
  (testing "given an entry linked whose forcing fails, stored again while it still fails, then once it works → unavailable twice, then taken"
    (call-in-temp-root
     (fn [root]
       (let [entries (sut/directory-entries root)]
         (with-redefs [durability/confirm! (constantly forcing-failed)]
           (is (= unavailable (anomaly/subtype (store/store-new! entries 1 stored-text))))
           (is (.exists (files/entry-file root 1)) "the entry stays linked")
           (is (= unavailable (anomaly/subtype (store/store-new! entries 1 stored-text)))))
         (is (= :anomalies.audit-sink/sequence-taken
                (anomaly/subtype (store/store-new! entries 1 stored-text)))))))))

(deftest ^{:stratum 2} an-entry-that-cannot-be-forced-leaves-the-append-pending-test
  (testing "given forcing fails for entry files only → append-pending with the claimed receipt; after a restart the next append stores it first, and each record is read back once"
    (call-in-temp-root
     (fn [^File root]
       (let [dir (File. root "entries")
             ledger-dir (File. root "ledger")
             confirm! durability/confirm!
             pending (with-redefs [durability/confirm! (fn [file]
                                                         (if (in-dir? dir file) forcing-failed (confirm! file)))]
                       (protocol/append! (open-sink sink-id dir ledger-dir) {:n 1}))
             sink (open-sink sink-id dir ledger-dir)
             next-answer (protocol/append! sink {:n 2})
             read (protocol/read-range sink 1 nil)]
         (is (= :anomalies.audit-sink/append-pending (anomaly/subtype pending)))
         (is (= unavailable (anomaly/subtype (get-in pending [:anomaly/data :audit/cause]))))
         (is (= 2 (:audit/sequence next-answer)))
         (is (= [{:n 1} {:n 2}] (mapv :audit/record read)))
         (is (= (get-in pending [:anomaly/data :audit/receipt])
                (select-keys (first read) [:audit/sequence :audit/digest]))))))))

(deftest ^{:stratum 2} a-claim-placed-but-not-forced-is-undone-test
  (testing "given the file ledger places the claim, then fails to force it → the ledger undoes it, the append returns the failure and nothing is stored; appended again, the record is entry 1"
    (call-in-temp-root
     (fn [^File root]
       (let [dir (File. root "entries")
             ledger-dir (File. root "ledger")
             publish-bytes! durability/publish-bytes!
             failed? (atom false)
             answer (with-redefs [durability/publish-bytes!
                                  (fn [file bytes publish!]
                                    (let [published (publish-bytes! file bytes publish!)]
                                      (if (and (in-dir? ledger-dir file) (compare-and-set! failed? false true))
                                        forcing-failed
                                        published)))]
                      (protocol/append! (open-sink sink-id dir ledger-dir) {:n 1}))
             sink (open-sink sink-id dir ledger-dir)]
         (is @failed?)
         (is (= :anomalies.agent-environment/ledger-unavailable (anomaly/subtype answer)))
         (is (= [] (protocol/read-range sink 1 nil)))
         (is (= [1 2] (mapv #(:audit/sequence (protocol/append! sink %)) [{:n 1} {:n 2}])))
         (is (= [{:n 1} {:n 2}] (mapv :audit/record (protocol/read-range sink 1 nil)))))))))

(deftest ^{:stratum 2} entry-bytes-that-are-not-utf8-break-the-chain-test
  (testing "given no entry, then bytes that are not UTF-8 in its place → none, then the chain broken there as unreadable"
    (call-in-temp-root
     (fn [root]
       (let [entries (sut/directory-entries root)
             _ (is (nil? (store/entry-text entries 2)))
             _ (Files/write (.toPath (files/entry-file root 2)) ^bytes not-utf8 (into-array OpenOption []))
             read (store/entry-text entries 2)]
         (is (= :anomalies.audit-sink/chain-broken (anomaly/subtype read)))
         (is (= {:audit/sequence 2 :chain/fault :chain/unreadable} (:anomaly/data read))))))))

(deftest ^{:stratum 2} a-store-that-cannot-read-or-write-is-unavailable-test
  (testing "given an entry path that is a directory, and an entry directory that is a file → the read and the write give the store unavailable"
    (call-in-temp-root
     (fn [root]
       (let [blocking-file (File. ^File root "file")]
         (.mkdir (files/entry-file root 3))
         (spit blocking-file "")
         (is (= unavailable (anomaly/subtype (store/entry-text (sut/directory-entries root) 3))))
         (is (= unavailable (anomaly/subtype (store/store-new! (sut/directory-entries blocking-file) 1 stored-text)))))))))

(deftest ^{:stratum 2} the-directory-sink-passes-every-check-test
  (testing "given a directory sink over a file ledger, reopened for each read → every check passes, each detection by its own fault"
    (call-in-temp-root
     (fn [root]
       (let [results (sut/run-conformance {:make-target (partial directory-target root)})]
         (is (every? #{:check/passed} (map :check/outcome results)) (pr-str results))
         (is (= 4 (count results)))
         (is (= detection-faults
                (into {} (keep (fn [{:check/keys [id detail]}]
                                 (when-let [fault (:fault detail)] [id fault])))
                      results))))))))

(deftest ^{:stratum 2} two-sinks-appending-at-once-share-one-chain-test
  (testing "given two sinks over one directory and ledger appending at once → each record is read back once, in one chain"
    (call-in-temp-root
     (fn [root]
       (let [dir (File. ^File root "entries")
             ledger-dir (File. ^File root "ledger")
             appenders (mapv (partial appender dir ledger-dir) [:a :b])
             receipts (mapcat #(deref % append-wait-ms [::timed-out]) appenders)
             read (protocol/read-range (open-sink sink-id dir ledger-dir) 1 nil)]
         (is (= (range 1 (inc (* 2 appends-each))) (sort (map :audit/sequence receipts)))
             (pr-str receipts))
         (is (= (set (for [writer [:a :b] n (range appends-each)] {:writer writer :n n}))
                (set (map :audit/record read))))
         (is (= (* 2 appends-each) (count read))))))))
