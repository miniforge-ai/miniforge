;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.first-publication-integration-test
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.record-lock-binding :as binding]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.native-runtime-fixtures :as native]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.record-call-fixtures :as call]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [ai.miniforge.file-durability.record-worker-client :as client]
            [ai.miniforge.file-durability.record-worker-process :as worker]
            [ai.miniforge.file-durability.wire-text :as wire]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} entry
  "ai.miniforge.file-durability.first-publication-peer")

(defn- ^{:stratum 0} resume! [^Process child reader]
  (with-open [out (.getOutputStream child)] (.write out (int \1)))
  (is (= :receipt/conflict (wire/decode (worker/read-line! reader))))
  (is (.waitFor child worker/timeout-ms TimeUnit/MILLISECONDS))
  (is (zero? (.exitValue child))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} compete! [root child reader]
  (let [path (storage/lock-file root)
        original (fs/path root "original.lock")
        winner (fs/path root "winner.lock")
        payload (fixture/content fixture/replacement)
        reserve (fixture/request :reserve {:record/content payload})]
    (is (not (fs/exists? (binding/receipt-file path))))
    (is (not (fs/exists? (storage/record-file root))))
    (fs/move path original)
    (let [created (:worker/reply (client/call! root reserve))
          update-request (fixture/request :compare-and-write {:record/expected (:record/checksum created)})]
      (is (= :created (:record/status created)))
      (is (= payload (:record/content created)))
      (is (not= (identity/read-identity path) (identity/read-identity original)))
      (fs/move path winner)
      (fs/move original path)
      (resume! child reader)
      (is (= :refused (get-in (client/call! root update-request) [:worker/reply :record/status])))
      (fs/move winner path {:replace-existing true})
      (is (= payload (get-in (client/call! root (fixture/request :read)) [:worker/reply :record/content])))
      (is (= :written (get-in (client/call! root update-request) [:worker/reply :record/status]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-only-the-receipt-winner-can-publish
  (support/with-root
    (fn [root]
      (let [^Process child (native/launch! root entry [])
            reader (io/reader (.getInputStream child))]
        (try+
          (let [ready (wire/decode (worker/read-line! reader))]
            (is (= :record/ready ready))
            (when (= :record/ready ready) (compete! root child reader)))
          (finally (descriptor/release! root (:record/exit-timeout-ms call/budget) child)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.first-publication-integration-test))
