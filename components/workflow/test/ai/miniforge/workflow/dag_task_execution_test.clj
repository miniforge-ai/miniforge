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
(ns ai.miniforge.workflow.dag-task-execution-test
  "Tests for workflow-result->dag-result's error-shape handling: a plain
   string sub-workflow error vs. a v2 multi-parent merge anomaly map
   short-circuited by run-mini-workflow before the sub-workflow runs; and
   a failed task's rate-limit judgement reaching the DAG's batch loop; and
   a governed task whose work is not on the remote at its end failing."
  (:require
   [clojure.test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-merge-anomaly :as merge-anomaly]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.dag-task-execution :as dag-task-execution]
   [ai.miniforge.workflow.rate-limit-judgment-fixtures :as judgment]
   [ai.miniforge.workflow.runner-environment :as env]))

;------------------------------------------------------------------------------ Layer 0

;; workflow-result->dag-result tests
(deftest ^{:stratum 0} workflow-result->dag-result-string-error-test
  (testing "plain string error (the common sub-workflow-failed path) passes
            through unchanged as dag/err's message"
    (let [wf-result (dag-plan/workflow-failure "Sub-workflow failed" dag-plan/zero-metrics)
          result    (dag-task-execution/workflow-result->dag-result :task-a "desc" wf-result)]
      (is (= "Sub-workflow failed" (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :merge/anomaly))))))

(deftest ^{:stratum 0} workflow-result->dag-result-merge-anomaly-test
  (testing "a v2 multi-parent merge anomaly map (run-mini-workflow's
            short-circuit before the sub-workflow runs) is unpacked to its
            own :anomaly/message for dag/err's message slot — not passed
            through as a raw map, which would make unwrap-anomaly fall back
            to its generic 'Unwrap called on error result' text — while the
            full anomaly stays reachable under :merge/anomaly for
            :anomaly/category-based classification downstream."
    (let [anomaly   (merge-anomaly/branch-unresolvable-anomaly
                     {:task/id :parent-a} {:exit 128 :err "fatal: bad revision"})
          wf-result (dag-plan/workflow-failure anomaly nil)
          result    (dag-task-execution/workflow-result->dag-result :task-c "desc" wf-result)]
      (is (= (:anomaly/message anomaly) (get-in result [:error :message]))
          "message is the anomaly's own text, not the raw map")
      (is (= anomaly (get-in result [:error :data :merge/anomaly]))
          "the full typed anomaly survives for downstream :anomaly/category classification")
      (is (= :anomalies/dag-multi-parent-branch-unresolvable
             (get-in result [:error :data :merge/anomaly :anomaly/category]))))))

(defn- ^{:stratum 0} failed-task-result
  "The DAG result of a task whose sub-workflow failed with PHASE-RESULTS and
   recorded no run error, as `run-mini-workflow` and
   `workflow-result->dag-result` build it."
  [phase-results]
  (let [run {:execution/status :failed
             :execution/errors []
             :execution/phase-results phase-results}
        context {:execution/run-pipeline-fn (fn [_sw _in _opts] run)
                 :execution/workflow {:workflow/pipeline []}
                 :execution/opts {:branch "main"}}
        task-def {:task/id (random-uuid) :task/description "desc" :task/deps []}]
    (dag-task-execution/workflow-result->dag-result
     :task-a "desc" (dag-task-execution/run-mini-workflow task-def context))))

(defn- ^{:stratum 0} task-result
  "The DAG result of a task whose sub-workflow ended as RUN."
  [run]
  (let [context {:execution/run-pipeline-fn (fn [_sw _in _opts] run)
                 :execution/workflow {:workflow/pipeline []}
                 :execution/opts {:branch "main"}}
        task-def {:task/id (random-uuid) :task/description "desc" :task/deps []}]
    (dag-task-execution/workflow-result->dag-result
     :task-a "desc" (dag-task-execution/run-mini-workflow task-def context))))

(defn- ^{:stratum 0} registered
  "The branch registry after the DAG registers RESULT, task :task-a's."
  [result]
  (let [registry (atom (dag/create-branch-registry))]
    (#'dag-loop/register-batch-branches! registry {:task-a result})
    (dag/lookup-branch @registry :task-a)))

(defn- ^{:stratum 0} boundary
  "CTX after a boundary persist at PHASE that returned RESULT, as
   `runner-phase-step/execute-phase` tracks it."
  [ctx phase result]
  (let [at (assoc ctx :execution/current-phase phase)]
    (->> (env/track-unpersisted at at result) (env/track-unpublished at result) (env/track-pushed result))))

(def ^{:stratum 0} ^:private commit-1
  "A commit a boundary persist pushed, as `git rev-parse HEAD` gives it."
  (apply str (repeat 40 "1")))

(def ^{:stratum 0} ^:private commit-2
  (apply str (repeat 40 "2")))

(def ^{:stratum 0} ^:private completed-governed-run
  {:execution/status :completed
   :execution/mode :governed
   :execution/task-branch "task/env-1"})

(defn- ^{:stratum 0} run-one-task-plan
  "Run a one-task plan through the DAG, its task ending with RESULT."
  [result]
  (let [[logger _] (log/collecting-logger)
        plan {:plan/id (random-uuid)
              :plan/name "test-plan"
              :plan/tasks [{:task/id (random-uuid)
                            :task/description "Task A"
                            :task/type :implement
                            :task/dependencies []}]}]
    (with-redefs [dag-orch/execute-single-task (fn [_task-def _context] result)]
      (binding [resilience/*sleep!* (fn [_] (throw (ex-info "unexpected sleep" {})))]
        (dag-orch/execute-plan-as-dag plan {:logger logger})))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-failed-task-carries-its-phase-s-rate-limit-judgement-test
  (testing "given verify's error, which verify judged not a rate limit, as the only error → it is carried"
    (let [result (failed-task-result
                  {:verify (judgment/judged-phase judgment/failing-tests-summary false)})]
      (is (= judgment/failing-tests-summary (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :rate-limited?])))))
  (testing "given implement ended on an unfinished check named for rate limits → it is carried"
    (let [result (failed-task-result {:implement judgment/unfinished-check-phase})]
      (is (= judgment/unfinished-check-reason (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :rate-limited?])))))
  (testing "given implement's rate limit beside an error verify judged not one → verify's judgement is not carried"
    (let [result (failed-task-result
                  {:implement (judgment/judged-phase judgment/limit-reply true)
                   :verify (judgment/judged-phase judgment/failing-tests-summary false)})]
      (is (= judgment/limit-reply (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?)))))
  (testing "given verify's error with no judgement against a rate limit → none is carried"
    (let [result (failed-task-result {:verify (judgment/judged-phase judgment/limit-reply nil)})]
      (is (= judgment/limit-reply (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?)))))
  (testing "given implement's error, which implement judged not a rate limit → none is carried"
    (let [result (failed-task-result
                  {:implement (judgment/judged-phase judgment/missed-limit-wording false)})]
      (is (= judgment/missed-limit-wording (get-in result [:error :message])))
      (is (not (contains? (get-in result [:error :data]) :rate-limited?))))))

(deftest ^{:stratum 1} the-dag-keeps-a-phase-s-rate-limit-judgement-test
  (doseq [[given phase-results]
          [["verify's error" {:verify (judgment/judged-phase judgment/failing-tests-summary false)}]
           ["implement's unfinished check" {:implement judgment/unfinished-check-phase}]]]
    (testing (str "given a task that failed on " given ", which reads as a rate limit → the run fails, not pauses")
      (let [result (run-one-task-plan (failed-task-result phase-results))]
        (is (not (:success? result)))
        (is (not (:paused? result)))
        (is (= 1 (:tasks-failed result))))))
  (testing "given a task that failed on implement's error → the run pauses for the rate limit"
    (let [result (run-one-task-plan
                  (failed-task-result
                   {:implement (judgment/judged-phase judgment/missed-limit-wording false)}))]
      (is (true? (:paused? result))))))

(deftest ^{:stratum 1} test-a-governed-task-whose-last-push-failed-fails
  (testing "given a completed governed run with phases still unpersisted →
            the task fails with a typed anomaly naming its branch and those
            phases, no branch is registered for dependents, and the DAG
            fails"
    (let [run    (-> completed-governed-run
                     (boundary :implement (dag/ok {:persisted? true :pushed? true :commit-sha commit-1}))
                     (boundary :verify (dag/err :persist-push-failed "rejected"))
                     (boundary :release (dag/err :persist-push-failed "rejected")))
          result (task-result run)
          anomaly (get-in result [:error :data :merge/anomaly])]
      (is (dag/err? result))
      (is (= :anomalies/dag-task-work-not-pushed (:anomaly/category anomaly)))
      (is (= {:task/branch "task/env-1" :execution/unpublished-phases [:release :verify]}
             (select-keys anomaly [:task/branch :execution/unpublished-phases])))
      (is (every? #(str/includes? (get-in result [:error :message]) %) ["task/env-1" "release, verify"]))
      (is (nil? (registered result)))
      (is (= 1 (:tasks-failed (run-one-task-plan result)))))))

(deftest ^{:stratum 1} test-a-later-push-makes-good-an-earlier-failed-one
  (testing "given a push rejected at one boundary and a later one that
            succeeds → the task is done, with the last pushed commit, and
            its branch is registered with that commit"
    (let [run    (-> completed-governed-run
                     (boundary :implement (dag/ok {:persisted? true :pushed? true :commit-sha commit-1}))
                     (boundary :verify (dag/err :persist-push-failed "rejected"))
                     (boundary :release (dag/ok {:persisted? true :pushed? true :commit-sha commit-2})))
          result (task-result run)]
      (is (dag/ok? result))
      (is (= commit-2 (get-in result [:data :task-commit-sha])))
      (is (= {:branch "task/env-1" :commit-sha commit-2}
             (select-keys (registered result) [:branch :commit-sha]))))))

(deftest ^{:stratum 1} test-a-governed-task-whose-last-commit-was-held-fails
  (testing "given a completed governed run whose last boundary committed its
            work but held it back, as an uninspectable secrets scan does →
            the task fails, naming the held phase, and no branch is
            registered"
    (let [run    (-> completed-governed-run
                     (boundary :implement (dag/ok {:persisted? true :pushed? true :commit-sha commit-1}))
                     (boundary :release (dag/ok {:persisted? true :pushed? false :commit-sha commit-2})))
          result (task-result run)
          anomaly (get-in result [:error :data :merge/anomaly])]
      (is (= :anomalies/dag-task-work-not-pushed (:anomaly/category anomaly)))
      (is (= [:release] (:execution/unpublished-phases anomaly)))
      (is (str/includes? (get-in result [:error :message]) "release"))
      (is (nil? (registered result))))))

(deftest ^{:stratum 1} test-a-held-commit-after-a-rejected-push-names-both
  (testing "given a push rejected at implement and a last boundary that
            commits but holds the commit back → the task fails, naming
            both phases"
    (let [result  (task-result (-> completed-governed-run
                                   (boundary :implement (dag/err :persist-push-failed "rejected"))
                                   (boundary :release (dag/ok {:persisted? true :pushed? false :commit-sha commit-2}))))
          anomaly (get-in result [:error :data :merge/anomaly])]
      (is (= [:implement :release] (:execution/unpublished-phases anomaly)))
      (is (str/includes? (get-in result [:error :message]) "implement, release")))))

(deftest ^{:stratum 1} test-unpushed-work-is-no-rate-limit
  (testing "given a held last boundary on a branch whose name reads as a
            rate limit → the task fails, judged no rate limit, and the DAG
            fails instead of pausing"
    (let [result (task-result (-> completed-governed-run
                                  (assoc :execution/task-branch "task/rate-limit")
                                  (boundary :release (dag/ok {:persisted? true :pushed? false :commit-sha commit-2}))))
          dag-result (run-one-task-plan result)]
      (is (resilience/rate-limit-error? result) "the message alone reads as a rate limit")
      (is (false? (get-in result [:error :data :rate-limited?])))
      (is (not (:paused? dag-result)))
      (is (= 1 (:tasks-failed dag-result))))))

(deftest ^{:stratum 1} test-a-pr-opened-before-an-unpushed-end-is-on-the-failure
  (doseq [[label persist] {"held"   (dag/ok {:persisted? true :pushed? false :commit-sha commit-2})
                           "failed" (dag/err :persist-push-failed "rejected")}]
    (testing (str "given release opened a PR and its boundary persist " label
                  " → the task fails with that PR on its failure, and :pr-infos leaves it out")
      (let [result (task-result (-> completed-governed-run
                                    (assoc-in [:execution/phase-results :release :result :output :workflow/pr-info]
                                              {:pr-number 7})
                                    (boundary :release persist)))
            dag-result (run-one-task-plan result)]
        (is (dag/err? result))
        (is (= 7 (get-in result [:error :data :pr-info :pr-number])))
        (is (= [7] (map #(get-in % [:pr-info :pr-number]) (:task-failures dag-result))))
        (is (nil? (:pr-infos dag-result)))))))

(deftest ^{:stratum 1} test-a-held-boundary-with-nothing-new-is-judged-by-the-pushed-commit
  (testing "given a last boundary held with nothing new to commit, which
            git-persist! reports as HEAD held back → done when HEAD is the
            commit implement pushed; when implement's push was rejected, the
            task fails, naming both phases"
    (let [held   (dag/ok {:persisted? true :pushed? false :commit-sha commit-1})
          done   (task-result (-> completed-governed-run
                                  (boundary :implement (dag/ok {:persisted? true :pushed? true :commit-sha commit-1}))
                                  (boundary :release held)))
          failed (task-result (-> completed-governed-run
                                  (boundary :implement (dag/err :persist-push-failed "rejected"))
                                  (boundary :release held)))]
      (is (dag/ok? done))
      (is (= commit-1 (get-in done [:data :task-commit-sha])))
      (is (= [:implement :release] (get-in failed [:error :data :merge/anomaly :execution/unpublished-phases]))))))

(deftest ^{:stratum 1} test-a-held-commit-the-remote-already-has-is-done
  (testing "given a held commit and a later pushing boundary that finds the
            remote branch already at HEAD → done, with that commit"
    (let [result (task-result (-> completed-governed-run
                                  (boundary :implement (dag/ok {:persisted? true :pushed? false :commit-sha commit-1}))
                                  (boundary :release (dag/ok {:persisted? false :no-changes? true :on-remote? true
                                                              :commit-sha commit-1}))))]
      (is (dag/ok? result))
      (is (= commit-1 (get-in result [:data :task-commit-sha]))))))

(deftest ^{:stratum 1} test-a-held-commit-a-later-push-carries-is-done
  (testing "given a held commit and a later boundary that pushes, which
            carries the held commit with it → done, with the later commit"
    (let [result (task-result (-> completed-governed-run
                                  (boundary :implement (dag/ok {:persisted? true :pushed? false :commit-sha commit-1}))
                                  (boundary :release (dag/ok {:persisted? true :pushed? true :commit-sha commit-2}))))]
      (is (dag/ok? result))
      (is (= commit-2 (get-in result [:data :task-commit-sha]))))))

(deftest ^{:stratum 1} test-a-local-task-is-not-checked-for-pushes
  (testing "given a completed local run with a held and an unpersisted phase
            → done, as before, since local mode keeps work in a bundle, not
            on a remote"
    (let [result (task-result (-> (assoc completed-governed-run :execution/mode :local)
                                  (boundary :implement (dag/ok {:persisted? true :pushed? false :commit-sha commit-1}))
                                  (boundary :release (dag/err :persist-failed "bundle failed"))))]
      (is (dag/ok? result))
      (is (= "task/env-1" (:branch (registered result)))))))
