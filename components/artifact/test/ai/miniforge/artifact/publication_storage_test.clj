;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-storage-test
  "Publication through the storage port: the in-memory fake, the directory
   adapter, and storage that answers wrongly."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-boundary :as boundary]
            [ai.miniforge.artifact.publication-codec :as codec]
            [ai.miniforge.artifact.publication-fixtures :refer [with-directory]]
            [ai.miniforge.artifact.publication-record :as record-codec]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} channel-interruption [directory]
  (let [file (java.io.File/createTempFile "channel" nil (java.io.File. ^String directory))]
    (with-open [input (java.io.FileInputStream. file)]
      (let [channel (.getChannel input)]
        (try
          (.interrupt (Thread/currentThread))
          (.read channel (java.nio.ByteBuffer/allocate 1))
          (catch java.io.IOException failure failure)
          (finally (Thread/interrupted)))))))

(defn- ^{:stratum 0} record [content]
  (artifact/build-artifact {:id (random-uuid) :type :manifest :version "1.0.0" :content content}))

(def ^{:stratum 0} down
  "What a storage that cannot be reached answers."
  (anomaly/anomaly :unavailable "storage is down" {}))

(defn- ^{:stratum 0} answering
  "Storage whose operations call `create`, `read` and `ids`, each `down`
   unless given."
  [{:keys [create read ids] :or {create (constantly down) read (constantly down) ids (constantly down)}}]
  (reify storage/PublicationStorage
    (create-record! [_ _id _record] (create))
    (read-record [_ _id] (read))
    (record-ids [_] (ids))))

(deftest ^{:stratum 0} a-storage-holds-its-own-bytes-test
  (testing "given a caller that changes an array it stored or read → the stored bytes do not change"
    (let [target (artifact/memory-publication-storage)
          id (random-uuid)
          bytes (byte-array [1 2 3])]
      (is (= :created (storage/create-record! target id bytes)))
      (aset-byte bytes 0 9)
      (aset-byte (storage/read-record target id) 1 9)
      (is (= [1 2 3] (vec (storage/read-record target id))))
      (is (= :exists (storage/create-record! target id bytes))))))

(deftest ^{:stratum 0} a-stored-record-that-is-not-an-artifact-is-a-fault-test
  (let [target (artifact/memory-publication-storage) id (random-uuid)]
    (is (= :created (storage/create-record! target id (record-codec/encode {:artifact/id id}))))
    (is (= :fault (:anomaly/type (artifact/read-published target id))))))

(deftest ^{:stratum 0} fatal-release-outranks-an-interrupted-write
  (let [fatal (Error.)
        interrupted (InterruptedException.)
        released (atom [])
        store #(throw interrupted)
        release! (fn [] (swap! released conj (.isInterrupted (Thread/currentThread))) (throw fatal))
        publish! #(boundary/store-with-cleanup (random-uuid) store release!)
        caught (cleanup/on-failure! #(cleanup/preserving-critical publish!) identity)
        restored? (Thread/interrupted)]
    (is (identical? fatal caught))
    (is (= [interrupted] (vec (.getSuppressed fatal))))
    (is (= [false] @released))
    (is restored?)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-publication
  "`target` keeps what is published to it, and only that."
  [target]
  (let [value (record {:verified true}) other (record {:verified false}) id (:artifact/id value)]
    (is (nil? (artifact/read-published target id)))
    (is (= [] (artifact/list-published target)))
    (is (= value (artifact/publish! target value)))
    (is (= value (artifact/publish! target value)) "publishing again is a retry")
    (is (= :conflict (:anomaly/type (artifact/publish! target (assoc value :artifact/content {})))))
    (is (= value (artifact/read-published target id)) "the refused content changed nothing")
    (is (= other (artifact/publish! target other)))
    (is (= #{value other} (set (artifact/list-published target))))))

(deftest ^{:stratum 1} one-racing-publisher-wins-test
  (let [target (artifact/memory-publication-storage)
        value (record {:writer 0})
        start (promise)
        writers (mapv #(future @start (artifact/publish! target (assoc value :artifact/content {:writer %}))) (range 8))]
    (deliver start true)
    (let [winners (remove anomaly/anomaly? (mapv deref writers))]
      (is (= [(artifact/read-published target (:artifact/id value))] winners)))))

(deftest ^{:stratum 1} only-a-stored-record-that-reads-back-is-published-test
  (let [value (record {})
        failure #(:anomaly/type (artifact/publish! (answering %) value))]
    (testing "given an anomaly → publish gives that anomaly"
      (is (= down (artifact/publish! (answering {}) value))))
    (testing "given an answer the port does not define, or a throw → unavailable"
      (doseq [create [(constantly nil) (constantly true) #(throw (ex-info "down" {}))]]
        (is (= :unavailable (failure {:create create})))))
    (testing "given a record said to be stored that does not read back → a fault"
      (doseq [read [nil (byte-array [1 2 3]) "text"] created [:created :exists]]
        (is (= :fault (failure {:create (constantly created) :read (constantly read)})))))
    (testing "given a read that fails → that failure, not a receipt"
      (is (= down (artifact/publish! (answering {:create (constantly :created)}) value))))))

(deftest ^{:stratum 1} a-read-that-fails-is-never-absence-test
  (is (= down (artifact/read-published (answering {}) (random-uuid))))
  (is (= down (artifact/list-published (answering {:read (constantly nil)}))))
  (testing "given an id whose record is gone, or cannot be read → listing is an anomaly, not a shorter list"
    (let [listed #(artifact/list-published (answering {:ids (constantly [(random-uuid)]) :read %}))]
      (is (= :fault (:anomaly/type (listed (constantly nil)))))
      (is (= down (listed (constantly down)))))))

(deftest ^{:stratum 1} a-listing-the-port-does-not-define-is-a-fault-test
  (doseq [ids [nil #{} {} () :none]]
    (testing (str "given " (pr-str ids) " for the stored ids → a fault, not a target without records")
      (is (= :fault (:anomaly/type (artifact/list-published (answering {:ids (constantly ids)}))))))))

(deftest ^{:stratum 1} a-record-over-the-limit-is-not-parsed-test
  (let [value (record {}) id (:artifact/id value)
        encoded (record-codec/encode value)
        padded (byte-array (concat encoded (repeat 64 (byte 32))))
        read-at (fn [limit] (with-redefs [codec/maximum-bytes limit] (artifact/read-published (answering {:read (constantly padded)}) id)))]
    (testing "given a whole record with white space after it → read up to the limit, and a fault over it"
      (is (= value (read-at (alength padded))))
      (is (= :fault (:anomaly/type (read-at (dec (alength padded)))))))))

(deftest ^{:stratum 1} only-a-path-or-a-storage-is-a-target-test
  (doseq [target [nil "" 42 {} (Object.)]]
    (is (= :invalid-input (:anomaly/type (artifact/publish! target (record {})))))
    (is (= :invalid-input (:anomaly/type (artifact/read-published target (random-uuid)))))
    (is (= :invalid-input (:anomaly/type (artifact/list-published target))))))

(deftest ^{:stratum 1} a-path-and-its-adapter-share-records-test
  (with-directory
    (fn [directory]
      (let [value (record {})]
        (is (= value (artifact/publish! (artifact/directory-publication-storage directory) value)))
        (is (= [value] (artifact/list-published directory)))))))

(deftest ^{:stratum 1} returned-interruption-does-not-skip-release
  (let [seen (atom [])
        store (fn [] (.interrupt (Thread/currentThread)) down)
        release! #(swap! seen conj (.isInterrupted (Thread/currentThread)))
        result (try (boundary/store-with-cleanup (random-uuid) store release!)
                    (finally (swap! seen conj (Thread/interrupted))))]
    (is (= down result))
    (is (= [false true] @seen))))

(defn- ^{:stratum 1} check-critical-read-and-write [cause interrupt?]
  (let [fail! #(throw (java.io.IOException. ^Throwable cause))
        target (answering {:create fail! :read fail!})
        value (record {})]
    (doseq [[expected call] [[:fault #(artifact/read-published target (:artifact/id value))]
                             [:unavailable #(artifact/publish! target value)]]]
      (is (= expected (:anomaly/type (call))))
      (let [result (cleanup/on-failure! #(cleanup/preserving-critical call) identity)
            interrupted? (Thread/interrupted)]
        (is (identical? cause result))
        (is (= interrupt? interrupted?)))
      (is (= expected (:anomaly/type (call)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} critical-storage-failures-are-opt-in-test
  (check-critical-read-and-write (Error.) false)
  (check-critical-read-and-write (InterruptedException.) true)
  (with-directory #(check-critical-read-and-write (channel-interruption %) true)))

(deftest ^{:stratum 2} every-target-publishes-alike-test
  (testing "given the in-memory fake" (check-publication (artifact/memory-publication-storage)))
  (testing "given a directory's path" (with-directory check-publication))
  (testing "given the directory adapter"
    (with-directory (comp check-publication artifact/directory-publication-storage))))
