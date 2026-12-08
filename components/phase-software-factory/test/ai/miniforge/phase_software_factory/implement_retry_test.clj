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
(ns ai.miniforge.phase-software-factory.implement-retry-test
  "The implement phase's in-place retries: the attempt count and last error
   an attempt carries to the next, so the phase's `:budget :iterations`
   binds."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base-context
  "A minimal execution context with a plan result."
  {:execution/id (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path "/tmp/test-worktree"
   :execution/input {:description "Test implementation"
                     :title "Add feature"
                     :intent "testing"}
   :execution/metrics {:tokens 0 :duration-ms 0}
   :execution/phase-results {:plan {:result {:status :success
                                             :output {:plan/tasks []}}}}})

(def ^{:stratum 0} budget
  "The implement phase's default `:budget :iterations`."
  (get-in implement/default-config [:budget :iterations]))

(defn ^{:stratum 0} plain-agent-error
  "An implementer error carrying no infra signal."
  [_ _ _]
  (response/error "Agent returned an unparseable answer"))

(defn ^{:stratum 0} echo-curator
  [{:keys [implementer-result]}]
  implementer-result)

(defn ^{:stratum 0} recording-invoke
  "`invoke-fn`, recording into `task-atom` the task it was given."
  [task-atom invoke-fn]
  (fn [implementer task agent-ctx]
    (reset! task-atom task)
    (invoke-fn implementer task agent-ctx)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-attempt
  "Run one implement attempt (enter, then leave) on `ctx` with the agent
   answering `invoke-fn` and the curator answering `curate-fn`. Returns
   [entered left task] where `task` is what the agent was given."
  [ctx invoke-fn curate-fn]
  (let [task (atom nil)]
    (with-redefs [agent/create-implementer (constantly {:type :mock-implementer})
                  agent/invoke (recording-invoke task invoke-fn)
                  agent/curate-implement-output curate-fn]
      (let [interceptor (phase/get-phase-interceptor {:phase :implement})
            entered ((:enter interceptor) (assoc ctx :phase-config {:phase :implement}))
            left ((:leave interceptor) entered)]
        [entered left @task]))))

(defn ^{:stratum 1} after-attempt
  "`base-context` after an implement attempt that ended with `status`,
   recorded as the workflow records it."
  [status iterations last-error]
  (assoc-in base-context [:execution/phase-results :implement]
            {:name :implement
             :status status
             :iterations iterations
             :last-error last-error}))

(deftest ^{:stratum 1} a-retry-task-is-numbered-as-its-attempt-test
  (testing "given a first attempt → no retry section"
    (is (not (contains? (:task (implement/build-implement-task base-context))
                        :task/prior-attempts))))
  (testing "given a second attempt → numbered 2, with the prior error"
    (let [ctx (assoc base-context :phase {:iterations 2 :last-error "drop"})
          prior (:task/prior-attempts (:task (implement/build-implement-task ctx)))]
      (is (= 2 (:attempt-number prior)))
      (is (= "drop" (:prior-error prior))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} only-a-retrying-attempt-hands-on-its-count-test
  (testing "given a prior :retrying attempt → its count and error under :phase"
    (is (= {:iterations 2 :last-error "drop"}
           (:phase (impl-context/with-prior-retry-state (after-attempt :retrying 2 "drop"))))))
  (testing "given a prior attempt that did not end :retrying → ctx unchanged"
    (doseq [ctx [(after-attempt :failed budget "drop")
                 (after-attempt :completed 2 nil)
                 base-context]]
      (is (= ctx (impl-context/with-prior-retry-state ctx))))))

(deftest ^{:stratum 2} an-attempt-continues-the-prior-attempts-count-test
  (testing "given a first attempt that errs → :retrying as attempt 2"
    (let [[_ left task] (run-attempt base-context plain-agent-error echo-curator)]
      (is (nil? (:task/prior-attempts task)))
      (is (= :retrying (get-in left [:phase :status])))
      (is (= 2 (get-in left [:phase :iterations])))))
  (testing "given a retry that errs → the count continues and the agent is told why"
    (let [[entered left task] (run-attempt (after-attempt :retrying 2 "drop")
                                           plain-agent-error echo-curator)]
      (is (= 2 (get-in entered [:phase :iterations])))
      (is (= {:attempt-number 2 :prior-error "drop"}
             (select-keys (:task/prior-attempts task) [:attempt-number :prior-error])))
      (is (= :retrying (get-in left [:phase :status])))
      (is (= 3 (get-in left [:phase :iterations])))))
  (testing "given the attempt at the default budget errs → the phase fails"
    (let [[_ left] (run-attempt (after-attempt :retrying budget "drop")
                                plain-agent-error echo-curator)]
      (is (= :failed (get-in left [:phase :status]))))))

;------------------------------------------------------------------------------ Fixtures
(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource "config/phase/test-support-namespaces.edn"]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
