;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.workflow.dag-delivered-run-test
  "After a DAG whose tasks opened their own pull requests, the run keeps
   them as its own, skips the phases its pipeline marks as work each task
   already did, and ends on a failure instead of redirecting into work it
   could not ship."
  (:require
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.execution :as execution]
   [ai.miniforge.workflow.execution-dag :as dag]
   [ai.miniforge.workflow.isolation-test-support :as isolation]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pr-infos
  [{:pr-number 11 :pr-url "https://example.test/pr/11" :branch "task-a"}])

(def ^{:stratum 0} entries
  [{:phase :plan}
   {:phase :implement}
   {:phase :verify :on-fail :implement}
   {:phase :review :on-fail :implement :skip-after-dag? true}
   {:phase :release :skip-after-dag? true}
   {:phase :done}])

(defn ^{:stratum 0} interceptor
  "The interceptor for pipeline ENTRY. Its :enter records the phase in RAN
   and leaves the phase's status from STATUSES on it (default :completed)."
  [ran statuses entry]
  (let [phase (:phase entry)
        status (get statuses phase :completed)]
    {:name phase
     :config entry
     :enter (fn [ctx]
              (swap! ran conj phase)
              (assoc ctx :phase {:name phase
                                 :status status
                                 :started-at 0
                                 :result (if (= :failed status)
                                           {:status :error :error {:message "tests failed"}}
                                           {:status :success :output {}})}))}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} after-dag
  "A context for ENTRIES whose plan phase just ran a successful DAG with
   DAG-PR-INFOS, at the phase after :implement."
  [dag-pr-infos]
  (let [workflow {:workflow/id :dag-delivered-run
                  :workflow/version "1.0.0"
                  :workflow/pipeline entries}
        planned (assoc (context/create-context workflow {:task "Test"} {})
                       :execution/attempt-phase :plan)]
    (dag/apply-dag-success planned
                           (cond-> {:artifacts [] :metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}}
                             (seq dag-pr-infos) (assoc :pr-infos dag-pr-infos))
                           nil
                           context/transition-to-completed
                           context/transition-to-failed)))

(defn ^{:stratum 1} run-phases
  "Step CTX through ENTRIES' interceptors until it leaves :running or STEPS
   run out. Returns [ctx phases-entered]."
  [ctx statuses steps]
  (let [ran (atom [])
        pipeline (mapv (partial interceptor ran statuses) entries)]
    (loop [ctx ctx n steps]
      (if (or (zero? n) (not= :running (:execution/status ctx)))
        [ctx @ran]
        (recur (execution/execute-phase-step pipeline ctx {} context/merge-metrics
                                             context/transition-to-completed
                                             context/transition-to-failed)
               (dec n))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} dag-success-keeps-the-tasks-pull-requests-test
  (testing "the run holds the PRs its DAG tasks opened"
    (is (= pr-infos (:execution/dag-pr-infos (after-dag pr-infos)))))
  (testing "a DAG whose tasks opened none leaves the key out"
    (is (not (contains? (after-dag nil) :execution/dag-pr-infos)))))

(deftest ^{:stratum 2} marked-phases-are-skipped-after-a-dag-test
  (let [start (after-dag pr-infos)
        [result ran] (run-phases start {} 10)]
    (is (= :verify (:execution/current-phase start)))
    (testing "verify runs; review and release are skipped, not entered"
      (is (= [:verify :done] ran))
      (is (= :completed (:execution/status result)))
      (doseq [phase [:review :release]]
        (is (true? (get-in result [:execution/phase-results phase :result :output :skipped]))
            (str phase " is recorded as skipped"))))))

(deftest ^{:stratum 2} marked-phases-run-without-a-dag-test
  (testing "the same pipeline enters review and release when no DAG ran"
    (let [workflow {:workflow/id :dag-delivered-run :workflow/version "1.0.0"
                    :workflow/pipeline entries}
          [result ran] (run-phases (context/create-context workflow {:task "Test"} {}) {} 10)]
      (is (= [:plan :implement :verify :review :release :done] ran))
      (is (= :completed (:execution/status result))))))

(deftest ^{:stratum 2} failure-after-delivered-prs-ends-the-run-test
  (testing "a verify failure after the tasks opened PRs fails the run"
    (let [[result ran] (run-phases (after-dag pr-infos) {:verify :failed} 10)
          error (last (:execution/errors result))]
      (is (= [:verify] ran))
      (is (= :failed (:execution/status result)))
      (is (= :dag-delivered-phase-failed (:type error)))
      (is (= :verify (:phase error)))
      (is (= :anomalies.workflow/dag-delivered-phase-failed
             (response/last-anomaly (:execution/response-chain result))))))
  (testing "without delivered PRs the same failure redirects to :implement"
    (let [[result ran] (run-phases (after-dag nil) {:verify :failed} 1)]
      (is (= [:verify] ran))
      (is (= :running (:execution/status result)))
      (is (= :implement (:execution/current-phase result)))
      (is (= 1 (:execution/redirect-count result))))))

(use-fixtures :once isolation/with-isolated-host)
