;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-environment-skip-test
  "A run with `:skip-environment?` acquires no worktree, so a workflow whose
   phases only transform data runs outside a git checkout. A run that also
   needs an environment is refused before anything is acquired."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.environment-test-fixtures :as env-fixtures]
   [ai.miniforge.workflow.runner-environment :as env]
   [ai.miniforge.workflow.runner-preparation :as sut]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} acquire
  "Call acquire-environment with `opts`, counting acquisitions in `calls`,
   under a user config that does not require governed execution. Returns
   the acquired environment and opts, or the `:anomalies/incorrect`
   refusal it throws."
  [calls opts]
  (with-redefs [config/user-config-requires-governed? (constantly false)
                env/acquire-execution-environment! (fn [& _] (swap! calls inc) {:environment-id "env-1"})]
    (try+
      (sut/acquire-environment {:workflow/id "wf-1"} {} opts)
      (catch [:anomaly/category :anomalies/incorrect] refusal refusal))))

(deftest ^{:stratum 0} a-skipped-run-logs-its-skipped-persist-as-info-test
  ;; Its phases persist nothing, and no workspace holds work to lose.
  (let [sink (atom [])]
    (with-redefs [env/env-logger (log/create-logger {:min-level :debug
                                                     :output #(swap! sink conj %)})]
      (is (nil? (env/persist-workspace-at-phase-boundary!
                 {:execution/opts {:skip-environment? true}}
                 {:execution/current-phase :extract})))
      (is (= [[:info :workflow/persist-skipped :environment-skipped]]
             (mapv (juxt :log/level :log/event #(get-in % [:data :reason])) @sink))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-run-that-skips-its-environment-acquires-none-test
  (let [calls (atom 0)
        opts {:execution-mode :local :skip-environment? true}]
    (is (= [nil opts] (acquire calls opts)))
    (is (zero? @calls)))
  (testing "off by default: a local run acquires its worktree"
    (let [calls (atom 0)]
      (is (= "env-1" (:environment-id (first (acquire calls {:execution-mode :local})))))
      (is (= 1 @calls)))))

(deftest ^{:stratum 1} test-a-run-that-skips-its-environment-refuses-options-that-need-one
  (testing "given a run that skips its environment and an option that needs one → refused, naming the option,
            and nothing is acquired"
    (doseq [[option value] [[:execution-mode :governed]
                            [:executor (env-fixtures/task-executor :worktree)]
                            [:environment-id "env-1"]
                            [:worktree-path "/checkout"]
                            [:sandbox-workdir "/workspace"]
                            [:resume-workspace {:branch "task"}]
                            [:expected-start-commit "abc123"]]]
      (let [calls (atom 0)
            refusal (acquire calls {:skip-environment? true option value})]
        (is (= :anomalies/incorrect (:anomaly/category refusal)) (pr-str option))
        (is (= option (:option refusal)))
        (is (zero? @calls) "nothing is acquired")))))

(comment ::skipped-environment)
