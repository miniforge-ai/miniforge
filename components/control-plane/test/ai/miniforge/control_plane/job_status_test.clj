;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.job-status-test
  (:require [ai.miniforge.control-plane.job-status :as status]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-job-completion-requires-agreement-with-all-observed-pods
  (let [complete {"type" "Complete" "status" "True"}
        desired {"succeeded" 1 "conditions" [complete]}
        pod {"status" {"phase" "Succeeded"}}
        settled? #(status/settled? {"status" %} [pod])]
    (is (settled? desired))
    (is (not (status/settled? {"status" desired} [])))
    (is (not (status/settled? {"status" desired} [pod {"status" {"phase" "Running"}}])))
    (doseq [kind ["FailureTarget" "Suspended" "Failed"]]
      (is (not (settled? (update desired "conditions" conj (assoc complete "type" kind))))))
    (is (not (settled? (assoc desired "succeeded" 2))))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.job-status-test))
