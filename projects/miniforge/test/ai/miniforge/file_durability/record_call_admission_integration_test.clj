;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.record-call-admission-integration-test
  (:require [ai.miniforge.file-durability.boundary.record-process :as process]
            [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0 :integration true} test-schema-invalid-calls-do-not-enter-the-native-boundary
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            request (record/request :reserve)]
        (is (= (fs/real-path root) (durability/resolve-qualified-root handle)))
        (with-redefs [core/operate-record! (fn [& _] (throw (AssertionError.)))]
          (doseq [args [[root request fixture/budget]
                        [handle (assoc request :record/operation :unknown) fixture/budget]
                        [handle request (dissoc fixture/budget :record/timeout-ms)]]]
            (is (= :invalid-input (:anomaly/type (apply durability/operate-record! args))))))
        (is (empty? (fs/list-dir root)))))))

(deftest ^{:stratum 0 :integration true} test-released-root-refuses-before-worker-start
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)]
        (is (= :qualified-root-released (durability/release-qualified-root! handle)))
        (with-redefs [process/start! (fn [& _] (throw (AssertionError.)))]
          (let [result (durability/operate-record! handle (record/request :reserve) fixture/budget)]
            (is (= :anomalies.file-durability/released-root (:anomaly/subtype result)))))
        (is (empty? (fs/list-dir root)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-call-admission-integration-test))
