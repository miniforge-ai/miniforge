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
(ns ai.miniforge.phase-software-factory.plan-test
  "Tests for the plan phase — specifically the policy-pack wiring that
   was added so the planner agent sees the same compiled standards
   pack the rest of the phases do."
  (:require
   [ai.miniforge.phase-software-factory.knowledge-helpers :as kb-helpers]
   [ai.miniforge.phase-software-factory.plan :as plan]
   [ai.miniforge.phase-software-factory.plan-agent :as plan-agent]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.response.interface :as response]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ leave-plan: cost + outcome reporting (regression for 2026-05-27 $0/double-emit)
(defn- ^{:stratum 0} leave-plan-ctx
  [result]
  {:phase {:started-at (- (System/currentTimeMillis) 1000) :result result}
   :execution/metrics {}})

(deftest ^{:stratum 0} build-planner-task-threads-behavior-addendum-test
  (testing "build-planner-task computes and attaches :task/behavior-addendum"
    (let [stub-addendum "\n\n## Policy Rules — Required Behaviors\n\n1. Plan rule body."]
      (with-redefs [phase/load-guidance-addendum
                    (fn [phase-kw _ctx]
                      (when (= :plan phase-kw) stub-addendum))
                    kb-helpers/inject-with-manifest
                    (fn [_store _role _tags]
                      {:formatted nil :manifest nil})]
        (let [{:keys [task]} (plan-agent/build-planner-task
                              {:description "Add feature"
                               :title "Feature"
                               :intent "testing"
                               :constraints nil}
                              {:exploration/files []}
                              nil)]
          (is (= stub-addendum (:task/behavior-addendum task))
              "planner task must carry the phase-filtered addendum so create-planner can append it to the system prompt"))))))

(deftest ^{:stratum 0} build-planner-task-omits-behavior-addendum-when-filter-returns-nil-test
  (testing "no :task/behavior-addendum key when phase/load-guidance-addendum yields nil"
    (with-redefs [phase/load-guidance-addendum (fn [_phase _ctx] nil)
                  kb-helpers/inject-with-manifest
                  (fn [_store _role _tags]
                    {:formatted nil :manifest nil})]
      (let [{:keys [task]} (plan-agent/build-planner-task
                            {:description "Add feature"
                             :title "Feature"
                             :intent "testing"
                             :constraints nil}
                            {:exploration/files []}
                            nil)]
        (is (not (contains? task :task/behavior-addendum))
            "no addendum key when filter yields nothing — avoids nil-valued task entries")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} leave-plan-failure-merges-tokens-and-emits-failure-test
  (testing "a FAILED plan result still merges spent tokens into :execution/metrics
            (no more $0.0000 on failure) and marks the phase :failed, not a false :completed"
    (with-redefs [phase/emit-phase-milestone! (fn [_ctx _phase _data] nil)]
      (let [out (plan/leave-plan (leave-plan-ctx
                                  (response/failure "plan failed"
                                                    {:tokens 4242 :metrics {:tokens 4242}})))]
        (is (= :failed (get-in out [:phase :status])))
        (is (= 4242 (get-in out [:execution/metrics :tokens]))
            "spent tokens MUST be merged even on failure")
        (is (not (some #{:plan} (get-in out [:execution :phases-completed])))
            "a failed plan is not counted as completed")))))

(deftest ^{:stratum 1} leave-plan-failure-merges-top-level-tokens-test
  (testing "tokens are recovered from a top-level :tokens when :metrics is absent"
    (with-redefs [phase/emit-phase-milestone! (fn [_ctx _phase _data] nil)]
      (let [out (plan/leave-plan (leave-plan-ctx
                                  (response/failure "boom" {:tokens 99})))]
        (is (= 99 (get-in out [:execution/metrics :tokens])))))))

(deftest ^{:stratum 1} leave-plan-keeps-a-gate-failure-test
  (testing "a plan its gates failed (a denial, or a decision the stream did not
            acknowledge) leaves :failed although the planner succeeded: it is not
            counted as completed and its completion is not reported as success"
    (let [emitted (atom nil)]
      (with-redefs [phase/emit-phase-milestone! (fn [_ctx _phase data] (reset! emitted data))]
        (let [planned (response/success {:plan/id (random-uuid) :plan/tasks [{:task/id (random-uuid)}]}
                                        {:tokens 100 :metrics {:tokens 100}})
              out (plan/leave-plan (assoc-in (leave-plan-ctx planned) [:phase :phase/status] :failed))]
          (is (= :failed (get-in out [:phase :status])))
          (is (not (some #{:plan} (get-in out [:execution :phases-completed]))))
          (is (not= :success (:outcome @emitted))))))))

(deftest ^{:stratum 1} leave-plan-success-merges-tokens-test
  (testing "a successful plan merges tokens, marks :completed, counts as completed,
            and leaves its termination reason in the phase map for the runner"
    (with-redefs [phase/emit-phase-milestone! (fn [_ctx _phase _data] nil)]
      (let [out (plan/leave-plan (leave-plan-ctx
                                  (response/success {:plan/id (random-uuid) :plan/tasks []}
                                                    {:tokens 100 :metrics {:tokens 100}})))]
        (is (= :completed (get-in out [:phase :status])))
        (is (= 100 (get-in out [:execution/metrics :tokens])))
        (is (some #{:plan} (get-in out [:execution :phases-completed])))
        (is (= :normal (get-in out [:phase :phase/termination-reason])))))))
