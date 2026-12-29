;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.deploy-workflow-redirect-test
  "The shipped deploy workflows never repeat an infrastructure change without
   limit: a failed apply ends the run, and a failed validation redeploys only
   within the redirect budget."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.workflow.fsm :as fsm]
            [ai.miniforge.workflow.runner-defaults :as defaults]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} compiled
  "The execution machine of the shipped workflow RESOURCE."
  [resource]
  (fsm/compile-execution-machine (edn/read-string (slurp (io/resource resource)))))

(defn- ^{:stratum 0} state-after
  "State id after a started run receives EVENTS in order."
  [machine events]
  (fsm/current-state
   (reduce (partial fsm/transition-execution machine)
           (fsm/start-execution machine (fsm/initialize-execution machine))
           events)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-failed-infrastructure-change-ends-the-run
  (testing "given a failed provision or deploy → the run fails; nothing is applied again"
    (let [quick (compiled "workflows/quick-deploy-v1.0.0.edn")
          standard (compiled "workflows/standard-deploy-v1.0.0.edn")]
      (is (= :failed (state-after quick [:phase/fail])) "quick-deploy: deploy")
      (is (= :failed (state-after standard [:phase/fail])) "standard-deploy: provision")
      (is (= :failed (state-after standard [:phase/succeed :phase/fail]))
          "standard-deploy: deploy"))))

(deftest ^{:stratum 1} test-failed-validation-redeploys-only-within-the-budget
  (testing "given validation keeps failing → it redeploys up to the limit, then the run fails"
    (let [machine (compiled "workflows/quick-deploy-v1.0.0.edn")
          failed-validations (fn [n] (mapcat (constantly [:phase/succeed :phase/fail]) (range n)))]
      (is (= :phase-0-deploy (state-after machine (failed-validations (defaults/max-redirects)))))
      (is (= :failed (state-after machine (failed-validations (inc (defaults/max-redirects)))))))))

(comment
  (state-after (compiled "workflows/quick-deploy-v1.0.0.edn") [:phase/fail]))
