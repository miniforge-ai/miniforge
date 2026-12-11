;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-race-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.record-exchange :as exchange]
            [ai.miniforge.file-durability.boundary.record-process :as process]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-call-race-fixtures :as race]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]])
  (:import [java.nio.file Files]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} substitute-unchanged! [context]
  (is (= (seq record/replacement) (seq (Files/readAllBytes (storage/record-file (:race/root context))))))
  (is (empty? (fs/list-dir (:race/neutral context)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-hot-qualified-read-stays-on-original-not-substituted-root
  (support/with-root
   (fn [parent]
     (let [context (race/pair! parent)]
       (with-redefs [process/builder (partial race/isolated-builder (:race/neutral context) process/builder)
                     exchange/send-request! (partial race/before-send! context exchange/send-request!)]
         (let [result (durability/operate-record! (:race/handle context) (record/request :read) fixture/budget)]
           (is (= :observed (:record/status result)))
           (is (= (record/content record/original) (:record/content result)))))
       (substitute-unchanged! context)))))

(deftest ^{:stratum 1 :integration true} test-post-admission-prelaunch-substitution-refuses-new-root
  (support/with-root
   (fn [parent]
     (let [context (race/pair! parent)]
       (with-redefs [process/builder (partial race/isolated-builder (:race/neutral context) process/builder)
                     process/start! (partial race/before-launch! context process/start!)]
         (is (anomaly/anomaly? (durability/operate-record! (:race/handle context) (record/request :read) fixture/budget))))
       (substitute-unchanged! context)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-call-race-integration-test))
