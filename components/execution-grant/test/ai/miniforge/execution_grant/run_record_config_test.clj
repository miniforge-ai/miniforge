;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-record-config-test
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.execution-grant.run-record-config :as settings]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} loaded-record-budget-is-the-deployed-data
  (let [revised (settings/load-budget "config/execution-grant/retained-run-record-example.edn")]
    (is (= (config/load-config-resource settings/resource) settings/budget))
    (is (= 10000 (:record/startup-timeout-ms settings/budget)))
    (is (not (contains? revised :record/startup-timeout-ms)))
    (is (< (:record/timeout-ms settings/budget) (:record/timeout-ms revised)))
    (is (< (:record/exit-timeout-ms settings/budget) (:record/exit-timeout-ms revised)))))

(deftest ^{:stratum 0} incomplete-or-unbounded-record-budgets-refuse
  (doseq [value [(dissoc settings/budget :record/exit-timeout-ms)
                 (assoc settings/budget :record/timeout-ms 0)
                 (assoc settings/budget :record/exit-timeout-ms (inc Integer/MAX_VALUE))
                 (assoc settings/budget :record/limit-bytes Long/MAX_VALUE)]]
    (with-redefs [config/load-config-resource (constantly value)]
      (is (thrown? clojure.lang.ExceptionInfo (settings/load-budget settings/resource))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-record-config-test))
