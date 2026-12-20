;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-spec-test
  (:require [ai.miniforge.file-durability.boundary.record-request :as request]
            [ai.miniforge.file-durability.record-fixtures :as fixture]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.wire-text :as wire]
            [malli.core :as m]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-record-reply-vocabulary
  (doseq [status [:missing :reserved :busy :refused :conflict]]
    (is (m/validate spec/Reply (reply/snapshot status nil))))
  (doseq [status [:observed :created :written :conflict]]
    (is (m/validate spec/Reply (reply/snapshot status fixture/original))))
  (doseq [overrides [{:record/status :accepted} {:record/checksum :absent}
                     {:record/content nil} {:record/content (inc spec/maximum-record-bytes)}]]
    (is (not (m/validate spec/Reply (merge (reply/snapshot :observed fixture/original) overrides))))))

(deftest ^{:stratum 0} test-record-content-is-bounded-by-the-callers-byte-limit
  (let [body (.getBytes (wire/encode (fixture/request :reserve)) java.nio.charset.StandardCharsets/UTF_8)]
    (is (nil? (request/decode body (dec (alength ^bytes fixture/original)))))
    (is (some? (request/decode body (alength ^bytes fixture/original))))))

(deftest ^{:stratum 0} test-fixed-record-operations-and-closed-path-vocabulary
  (let [checksum (:record/checksum (reply/snapshot :observed fixture/original))]
    (is (m/validate spec/Request (fixture/request :compare-bound {:record/expected checksum})))
    (is (not (m/validate spec/Request (fixture/request :compare-bound {:record/expected :absent})))))
  (doseq [operation [:read :reserve :compare-and-write]]
    (is (m/validate spec/Request (fixture/request operation))))
  (doseq [overrides [{:record/id "../foreign"} {:record/id (str fixture/id "\n")}
                     {:record/operation :eval} {:program "untrusted"}
                     {:record/content "unexpected"}]]
    (is (not (m/validate spec/Request (fixture/request :read overrides)))))
  (is (nil? (request/read-limit "0")))
  (is (nil? (request/read-limit (str (inc spec/maximum-record-bytes)))))
  (is (= 1 (request/read-limit "1"))))

(deftest ^{:stratum 0} test-wire-rejects-additional-values
  (let [encoded (wire/encode (fixture/request :read))]
    (is (nil? (wire/decode (str encoded " nil"))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-spec-test))
