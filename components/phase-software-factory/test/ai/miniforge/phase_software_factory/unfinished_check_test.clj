;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.unfinished-check-test
  "A gate denial that holds only checks that never finished, such as a
   linter stopped at its deadline, is not the implementer's to fix: the
   phase ends with a verdict of its own, and no later attempt is told to
   repair it."
  (:require [ai.miniforge.phase-software-factory.implement :as implement]
            [ai.miniforge.phase-software-factory.implement-context :as impl-context]
            [ai.miniforge.phase-software-factory.verify :as verify]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reason
  "Why the stopped linter never finished."
  "The stratum-lint check did not finish within 180000 ms and was stopped.")

(def ^{:stratum 0} finding
  "A linter's finding in the change."
  {:type :lint-failed :message "SL003 file uses 4 distinct layers"})

(defn ^{:stratum 0} leave
  "The phase map LEAVE-FN leaves for a phase whose agent RESULT its gates
   denied with FAILURES, its workflow sending failures back to implement."
  [leave-fn result failures]
  (:phase (leave-fn {:phase-config {:on-fail :implement}
                     :phase {:started-at (System/currentTimeMillis)
                             :iterations 1
                             :budget {:iterations 3}
                             :result result
                             :phase/status :failed
                             :phase/gate-failures failures}
                     :execution {:phases-completed []}
                     :execution/metrics {:tokens 0 :duration-ms 0}})))

(def ^{:stratum 0} phases
  "Each phase whose gates run a linter: its leave handler, and its verdict
   when no check finished."
  {:implement [implement/leave-implement :implement/check-unfinished]
   :verify    [verify/leave-verify :verify/check-unfinished]})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} stopped
  "The error of a linter stopped at its deadline. Its output names a rate
   limit that is not the model's."
  {:type :lint-failed
   :message (str reason "\nAPI rate limit exceeded")
   :check/unfinished reason})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-check-that-never-finished-ends-the-phase-by-name
  (doseq [[phase-name [leave-fn verdict]] phases]
    (testing (str "given " phase-name "'s work done and only a stopped check → " verdict)
      (let [phase (leave leave-fn {:status :success} [{:gate :lint :errors [stopped]}])]
        (is (= [:failed verdict] ((juxt :status :verdict) phase)))
        (is (= verdict (get-in phase [:result :output :phase/verdict])))
        (testing "its error says which check, without the check's output, which the DAG would read as a rate limit"
          (is (= reason (get-in phase [:error :message]))))))
    (testing (str "given a finding beside it in " phase-name " → sent back for repair")
      (let [failures [{:gate :lint :errors [stopped finding]}]]
        (is (= :repair-requested (:verdict (leave leave-fn {:status :success} failures))))))
    (testing (str "given an agent error beside it in " phase-name " → the error decides")
      (let [result {:status :error :error {:message "Tests failed: 1"}}]
        (is (= :repair-requested
               (:verdict (leave leave-fn result [{:gate :lint :errors [stopped]}]))))))))

(deftest ^{:stratum 2} a-later-attempt-is-not-told-to-repair-it
  (let [denial  [{:gate :lint :errors [stopped finding]} {:gate :other :errors [stopped]}]
        to-fix  [{:gate :lint :errors [finding]}]
        history [{:phase :implement :gate-failures denial}]]
    (doseq [phase-name [:implement :verify]]
      (testing (str "given " phase-name "'s last denial → only its finding")
        (is (= to-fix (impl-context/prior-gate-failures
                       {:execution/phase-results {phase-name {:phase/gate-failures denial}}})))))
    (testing "given only stopped checks → no denial to repair"
      (is (nil? (impl-context/prior-gate-failures
                 {:execution/phase-results {:implement {:phase/gate-failures (rest denial)}}}))))
    (testing "given the run's earlier denials → only their findings"
      (is (= to-fix (impl-context/earlier-gate-failures {:execution/gate-failure-history history} nil))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.unfinished-check-test))
