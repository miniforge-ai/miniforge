;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.oci-output-integration-test
  (:require [ai.miniforge.dag-executor.oci-output-fixtures :as fixture]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify-reply [reply]
  ;; The JVM may close inherited pipes at parent exit; BB can retain them.
  (if (= 124 (:exit reply))
    (do (is (= "" (:out reply)))
        (is (str/includes? (:err reply) (str fixture/timeout-ms))))
    (is (= [3 "out\n" "err\n"] ((juxt :exit :out :err) reply)))))

(deftest ^{:stratum 0 :integration true} test-completed-oci-output-keeps-the-process-result
  (doseq [run (fixture/runners)]
    (is (= [3 "out\n" "err\n"] ((juxt :exit :out :err) (run fixture/plain-argv))))))

(deftest ^{:stratum 0 :integration true} test-stalled-oci-capture-times-out-and-discards-output
  (doseq [run (fixture/runners)]
    (let [reply (fixture/stalled-call! run)]
      (is (= 124 (:exit reply)))
      (is (= "" (:out reply)))
      (is (str/includes? (:err reply) (str fixture/timeout-ms))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-real-descendant-cannot-hold-oci-capture-past-the-deadline
  (fs/with-temp-dir [directory {}]
    (doseq [run (fixture/runners)]
      (let [{:keys [reply elapsed-ms]} (fixture/orphan-call! directory run)]
        (is (< elapsed-ms fixture/latency-ceiling-ms))
        (verify-reply reply)))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.oci-output-integration-test))
