;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-frames-test
  (:require [ai.miniforge.file-durability.boundary.record-frames :as frames]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-call-spec :as spec]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-reply :as reply]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-operation-budget-is-explicit-finite-and-closed
  (is (m/validate spec/Budget fixture/budget))
  (doseq [invalid [nil {} (dissoc fixture/budget :record/exit-timeout-ms)
                   (assoc fixture/budget :record/timeout-ms 0)
                   (assoc fixture/budget :record/startup-timeout-ms 0)
                   (assoc fixture/budget :record/startup-timeout-ms (inc Integer/MAX_VALUE))
                   (assoc fixture/budget :record/limit-bytes 0)
                   (assoc fixture/budget :extra/setting true)]]
    (is (not (m/validate spec/Budget invalid)))))

(deftest ^{:stratum 0} test-stdout-frames-require-newline-within-byte-bound
  (is (= "ok" (frames/line! (fixture/input "ok\n") 2)))
  (is (nil? (frames/line! (fixture/input "ok") 2)))
  (is (nil? (frames/line! (fixture/input "oversized\n") 2))))

(deftest ^{:stratum 0} test-reply-validation-confirms-content-and-checksum
  (let [limit-bytes (:record/limit-bytes fixture/budget)
        other-checksum (:record/checksum (reply/snapshot :observed record/replacement))]
    (is (= (reply/snapshot :observed record/original)
           (frames/response! (fixture/response-input {}) limit-bytes)))
    (doseq [overrides [{:record/status :unexpected} {:record/content nil}
                       {:record/checksum :absent} {:extra/field true}
                       {:record/checksum other-checksum}]]
      (is (nil? (frames/response! (fixture/response-input overrides) limit-bytes))))
    (is (nil? (frames/response! (fixture/response-input {}) (dec (alength ^bytes record/original)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-frames-test))
