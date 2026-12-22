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
(ns ai.miniforge.workflow.simple-workflow-definition-test
  "The :simple workflow counts a run as passed only after its tests pass
   and its review approves."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.workflow.dag-sub-workflow :as dag-sub-workflow]
   [ai.miniforge.workflow.execution-transition :as transition]
   [ai.miniforge.workflow.fsm :as fsm]
   [ai.miniforge.workflow.loader :as loader]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private simple-workflow-resources
  "Both copies of the current :simple workflow. The loader reads the
   versioned file when a run names version 2.1.0 and the unversioned one
   when it names none."
  ["workflows/simple.edn" "workflows/simple-v2.1.0.edn"])

(def ^{:stratum 0} ^:private recorded-version
  "The version a :simple run started before review was added records. A
   resume loads the workflow at the version the run recorded."
  "2.0.0")

(def ^{:stratum 0} ^:private current-version
  "The version that added review."
  "2.1.0")

(def ^{:stratum 0} ^:private unnamed-version
  "What a run that names no version asks the loader for."
  "latest")

(def ^{:stratum 0} ^:private completed-result
  "A phase result that succeeded: the machine moves on to the next phase
   in the pipeline."
  {:status :completed})

(def ^{:stratum 0} ^:private failed-result
  "A phase result that failed, such as a gate denial or a review that
   requests changes: the machine moves to the phase's :on-fail target."
  {:status :failed})

(defn- ^{:stratum 0} read-workflow
  [resource-path]
  (edn/read-string (slurp (io/resource resource-path))))

(defn- ^{:stratum 0} phase-ids
  [workflow]
  (mapv :phase (:workflow/pipeline workflow)))

(defn- ^{:stratum 0} phase-entry
  [workflow phase-id]
  (some #(when (= phase-id (:phase %)) %) (:workflow/pipeline workflow)))

(defn- ^{:stratum 0} state-after
  "The machine state the workflow reaches after the given phase results,
   each turned into an event the way a run's step turns it. A checkpoint
   saves this state."
  [workflow results]
  (let [machine (fsm/compile-execution-machine workflow)
        start   (fsm/start-execution machine (fsm/initialize-execution machine))
        step    (fn [state result]
                  (fsm/transition-execution machine state
                                            (transition/determine-phase-event {} result)))]
    (reduce step start results)))

(defn- ^{:stratum 0} current-phase
  "The phase the workflow's machine runs in `state`; nil when the machine
   has no such state."
  [workflow state]
  (fsm/current-phase-id (fsm/compile-execution-machine workflow) state))

(defn- ^{:stratum 0} load-simple
  [version]
  (:workflow (loader/load-workflow :simple version {:skip-cache? true})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private verified-results
  "Plan, implement and verify each completed."
  [completed-result completed-result completed-result])

(defn- ^{:stratum 1} phase-after
  "The phase the workflow's machine is in after the given phase results."
  [workflow results]
  (current-phase workflow (state-after workflow results)))

;; Tests
(deftest ^{:stratum 1} test-simple-workflow-verifies-and-reviews-before-done
  (doseq [resource-path simple-workflow-resources]
    (testing (str "given " resource-path " → verify then review run after implement and before done")
      (let [workflow (read-workflow resource-path)]
        (is (= [:plan :implement :verify :review :done] (phase-ids workflow)))
        (is (= :implement (:on-fail (phase-entry workflow :verify)))
            "A failed verify returns to implement with the failures.")
        (is (not (contains? (phase-entry workflow :verify) :gates))
            "Verify keeps the registry's gate list, which includes tests-pass.")
        (is (= :implement (:on-fail (phase-entry workflow :review)))
            "Requested changes return to implement with the review.")
        (is (not (contains? (phase-entry workflow :review) :gates))
            "Review keeps the registry's gate list, which includes review-approved.")))))

(deftest ^{:stratum 1} test-simple-dag-task-runs-verify-and-review
  (testing "given a DAG task under :simple → the task's sub-workflow runs verify and review"
    (let [context  {:execution/workflow (read-workflow (first simple-workflow-resources))}
          task-def {:task/id "task-a" :task/description "Add a predicate"}]
      (is (= [:implement :verify :review :done]
             (phase-ids (dag-sub-workflow/task-sub-workflow task-def context)))))))

(deftest ^{:stratum 1} test-a-new-simple-run-loads-the-review-pipeline
  (testing "given a run that names no version → it loads 2.1.0, with review"
    (let [workflow (load-simple unnamed-version)]
      (is (= current-version (:workflow/version workflow)))
      (is (= [:plan :implement :verify :review :done] (phase-ids workflow))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-simple-implement-repairs-a-denial
  (doseq [resource-path simple-workflow-resources]
    (testing (str "given " resource-path " and a gate-denied implement → implement runs again")
      (is (= :implement (phase-after (read-workflow resource-path)
                                     [completed-result failed-result]))
          "The next implement attempt gets the denial in its prompt."))))

(deftest ^{:stratum 2} test-simple-review-gates-done
  (doseq [resource-path simple-workflow-resources]
    (let [workflow (read-workflow resource-path)]
      (testing (str "given " resource-path " and a verified run → review runs next")
        (is (= :review (phase-after workflow verified-results))))
      (testing (str "given " resource-path " and a review that requests changes → implement runs next")
        (is (= :implement (phase-after workflow (conj verified-results failed-result)))))
      (testing (str "given " resource-path " and an approving review → the run is done")
        (is (= :done (phase-after workflow (conj verified-results completed-result))))))))

(deftest ^{:stratum 2} test-simple-already-done-claim-is-verified
  (doseq [resource-path simple-workflow-resources]
    (let [workflow (read-workflow resource-path)]
      (testing (str "given " resource-path " and a plan that reports the work done → implement runs next")
        (is (= :implement (phase-after workflow [{:status :already-satisfied}]))))
      (testing (str "given " resource-path " and an implement that reports the work done → verify runs next")
        (is (= :verify (phase-after workflow [completed-result
                                              {:status :already-implemented}])))))))

(deftest ^{:stratum 2} test-a-run-recorded-before-review-resumes-on-its-own-pipeline
  (let [recorded    (load-simple recorded-version)
        current     (load-simple current-version)
        saved-state (state-after recorded verified-results)]
    (testing "given a run recorded under 2.0.0 → resume loads the 2.0.0 pipeline, without review"
      (is (= [:plan :implement :verify :done] (phase-ids recorded))))
    (testing "given the state it saved after verify → the 2.0.0 pipeline continues it at done"
      (is (= :done (current-phase recorded saved-state))))
    (testing "given that state under the 2.1.0 pipeline → no phase runs it, so 2.0.0 must stay as it was"
      (is (nil? (current-phase current saved-state))))))
