;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.anchored-probe-spec-test
  (:require [ai.miniforge.file-durability.anchored-probe-spec :as spec]
            [ai.miniforge.file-durability.anchored-probe-test-fixtures :as fixture]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.anchored-probe-peer :as peer]
            [ai.miniforge.file-durability.boundary.lock-probe :as locks]
            [ai.miniforge.file-durability.boundary.publication-probe :as publication]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unreaped-lock-peer! [& _]
  (throw+ (boundary/unreaped-peer "miniforge-lock-probe-retained")))

(defn- ^{:stratum 0} child-status [lock-check]
  (with-redefs [identity/read-identity (constantly (identity/value 0 1))
                publication/check! (constantly :publication-verified)
                locks/check! lock-check]
    (#'peer/status [(pr-str (fixture/request))])))

(deftest ^{:stratum 0} test-native-request-is-closed-and-peer-paths-are-transport-strings
  (let [request (fixture/request)
        qualifying (fixture/qualification-request)]
    (is (m/validate spec/Request request))
    (is (m/validate spec/Request qualifying))
    (is (= fixture/profile (:probe/storage-profile qualifying)))
    (doseq [invalid [nil {} (assoc request :probe/command [])
                     (assoc qualifying :probe/storage-profile nil)
                     (assoc-in request [:probe/peer :peer/executable] (java.io.File. "."))
                     (assoc-in request [:probe/peer :peer/executable] ".")
                     (assoc-in request [:probe/peer :peer/classpath] ".")
                     (assoc-in request [:probe/peer :peer/classpath] "")]]
      (is (false? (m/validate spec/Request invalid))))))

(deftest ^{:stratum 0} test-probe-budget-requires-bounded-execution-and-cleanup
  (let [budget (fixture/budget 1 1)]
    (is (m/validate spec/Budget budget))
    (doseq [invalid [(dissoc budget :probe/timeout-ms)
                     (dissoc budget :probe/exit-timeout-ms)
                     (assoc budget :probe/timeout-ms 0)
                     (assoc budget :probe/exit-timeout-ms Long/MAX_VALUE)
                     (assoc budget :probe/retry true)]]
      (is (false? (m/validate spec/Budget invalid))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-child-reports-unresolved-lock-peer-cleanup-with-its-own-exit-status
  (is (= spec/unresolved-cleanup-status (child-status unreaped-lock-peer!)))
  (is (= 1 (child-status (constantly false))))
  (is (= 0 (child-status (constantly true)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.anchored-probe-spec-test))
