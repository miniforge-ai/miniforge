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
(ns ai.miniforge.phase-software-factory.review-reviewer-failure-test
  "A reviewer that returns an error and no review decision never reviewed
   the change. The review phase fails with the terminal
   `:review/reviewer-failed` verdict and the reviewer's own error, instead
   of redirecting to implement, which cannot fix a reviewer that did not
   run."
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.phase-software-factory.review]
   [ai.miniforge.phase-software-factory.review-convergence :as rconv]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private phase-test-config-resource
  "Phase loader config that registers only the namespaces these tests load."
  "config/phase/test-support-namespaces.edn")

(def ^{:stratum 0} ^:private launch-failure-message
  "The error the 2026-12-04 Linux dogfood reviewer hit: its system prompt
   passed the 128 KiB argv limit, so the CLI never started."
  "Cannot run program \"claude\": Exec failed, error: 7 (Argument list too long)")

(def ^{:stratum 0} ^:private context-overflow-result
  "The reviewer's own no-verdict exit, `context-overflow-error-result`."
  {:status :error
   :error {:message "Review prompt exceeds the model's context window"
           :data {:code :reviewer/context-overflow}}
   :metrics {:tokens 0 :duration-ms 120}})

(def ^{:stratum 0} ^:private backend-timeout-result
  "The reviewer's timeout exit, `timeout-only-error-result`."
  {:status :error
   :error {:message "Adaptive timeout: No stream output for 360000ms"
           :data {:code :reviewer/backend-timeout}}
   :metrics {:tokens 9 :duration-ms 360087}})

(def ^{:stratum 0} ^:private unparseable-outputs
  "Reviewer LLM output that is not a review, for the first call and for
   the one enumeration retry."
  ["The change looks fine to me." "Still no review map here."])

(def ^{:stratum 0} ^:private reviewed-change
  "A one-file change inside its review scope."
  {:artifact/id (random-uuid)
   :artifact/type :code
   :artifact/content {:code/files [{:path "src/example.clj"
                                    :content "(ns example)"
                                    :action :create}]}
   :task/scope ["src"]})

(def ^{:stratum 0} ^:private decision-inputs
  "`compute-review-decision` inputs other than the result: a first review
   cycle within budget whose `:review-approved` gate failed."
  {:prior-fingerprints []
   :prior-blocking-counts []
   :prior-warning-only-count 0
   :within-budget? true
   :gate-failed? true
   :max-no-progress-attempts rconv/default-max-no-progress-attempts
   :absolute-max-attempts rconv/default-absolute-max-redirect-attempts
   :max-warning-only-cycles rconv/default-max-warning-only-cycles
   :warning-churn-policy rconv/default-warning-churn-policy})

(def ^{:stratum 0} ^:private converging-history
  "Convergence history after four reviews whose blocking count shrank each
   cycle: two cycles short of the default ceiling of six."
  {:review-fingerprints    [[[:blocking "src/a.clj" 1 "A"]] [[:blocking "src/b.clj" 2 "B"]]
                            [[:blocking "src/c.clj" 3 "C"]] [[:blocking "src/d.clj" 4 "D"]]]
   :review-blocking-counts [5 4 3 2]})

(def ^{:stratum 0} ^:private one-blocking-review-result
  "A review that requests changes for one new blocking issue."
  {:output {:review/decision :changes-requested
            :review/issues [{:severity :blocking :file "src/e.clj" :line 5
                             :description "E"}]}
   :metrics {:tokens 100 :duration-ms 5000}})

(defn- ^{:stratum 0} leave-review-with
  "Run the review interceptor's leave step on a first-iteration context
   whose phase result is `result` and whose execution state is `execution`."
  ([result] (leave-review-with result {}))
  ([result execution]
   (let [ctx {:phase {:started-at (- (System/currentTimeMillis) 100)
                      :iterations 1
                      :budget {:iterations 4}
                      :result result}
              :phase-config {:phase :review}
              :execution execution
              :execution/phase-results {}
              :execution/input {:description "test task"}
              :execution/metrics {}}]
     ((:leave (phase/get-phase-interceptor {:phase :review})) ctx))))

(deftest ^{:stratum 0} reviewer-failed-is-a-review-verdict-test
  (testing "given the verdict set the FSM reads → it declares :review/reviewer-failed"
    (is (contains? @#'rconv/verdicts :review/reviewer-failed))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private launch-failure-result
  "What `enter-review` stores when `agent/invoke` throws:
   `(response/failure e)`, which has `:success false` and no `:output`."
  {:success false
   :error {:message launch-failure-message
           :data {:exception/class "java.io.IOException"}}
   :metrics {:tokens 0 :duration-ms 94}})

(defn- ^{:stratum 1} decide
  "The decision for `result`, with the review decision read from its output
   as `leave-review` reads it."
  [result overrides]
  (rconv/compute-review-decision
   (merge decision-inputs
          {:review-artifact (:output result)
           :review-decision (get-in result [:output :review/decision])
           :result result}
          overrides)))

(defn- ^{:stratum 1} unparseable-review-result
  "The reviewer agent's result when its LLM never returns a review."
  []
  (let [reviewer (agent/create-reviewer
                  {:llm-backend (llm/mock-client {:outputs unparseable-outputs})
                   :gates []})]
    (agent/invoke reviewer reviewed-change {})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reviewer-failed?-test
  (testing "given an error result with no review decision → the reviewer failed"
    (is (true? (rconv/reviewer-failed? launch-failure-result nil)))
    (is (true? (rconv/reviewer-failed? context-overflow-result nil))))
  (testing "given a review decision, or a result that is not an error → it did not"
    (is (false? (rconv/reviewer-failed? {:status :error} :rejected)))
    (is (false? (rconv/reviewer-failed? {:status :success :output {}} nil)))))

(deftest ^{:stratum 2} leave-review-reports-the-reviewer-error-test
  (testing "given the reviewer never ran → verdict and anomaly carry its own error"
    (let [phase-state (:phase (leave-review-with launch-failure-result))]
      (is (= :review/reviewer-failed (:verdict phase-state)))
      (is (= :review/reviewer-failed (get-in phase-state [:result :output :phase/verdict])))
      (is (= :failed (:status phase-state)))
      (is (= :anomalies.review/reviewer-failed (get-in phase-state [:error :anomaly/category])))
      (is (= launch-failure-message (get-in phase-state [:error :message])))
      (is (nil? (:phase/handoff phase-state)) "no repair handoff to implement"))))

(deftest ^{:stratum 2} failed-review-leaves-convergence-history-alone-test
  (testing "given a failed reviewer → no fingerprint or blocking count is recorded"
    (let [execution (:execution (leave-review-with launch-failure-result converging-history))]
      (is (= converging-history
             (select-keys execution [:review-fingerprints :review-blocking-counts])))))
  (testing "given the retry then requests changes → the fifth review, not the ceiling"
    (let [failed (leave-review-with launch-failure-result converging-history)
          retry  (leave-review-with one-blocking-review-result (:execution failed))]
      (is (= :repair-requested (get-in retry [:phase :verdict])))
      (is (= [5 4 3 2 1] (get-in retry [:execution :review-blocking-counts]))))))

(deftest ^{:stratum 2} failed-reviewer-gets-the-terminal-verdict-test
  (doseq [[label result] [["a launch failure" launch-failure-result]
                          ["a context overflow" context-overflow-result]]]
    (testing (str "given " label " → :review/reviewer-failed, phase :failed")
      (let [{:keys [verdict phase-status]} (decide result {})]
        (is (= :review/reviewer-failed verdict))
        (is (= :failed phase-status)))))
  (testing "given a failed reviewer and no failed gate → the phase still fails"
    (is (= :failed (:phase-status (decide launch-failure-result {:gate-failed? false})))))
  (testing "given a backend timeout → its own verdict keeps priority"
    (is (= :review/backend-timeout (:verdict (decide backend-timeout-result {}))))))

(deftest ^{:stratum 2} unparseable-review-is-a-reviewer-failure-test
  (testing "given reviewer output that never parses, even on the enumeration retry → :review/reviewer-failed"
    (let [result (unparseable-review-result)
          {:keys [verdict phase-status]} (decide result {:gate-failed? false})]
      (is (= :review/reviewer-failed verdict))
      (is (= :failed phase-status))
      (is (nil? (get-in result [:output :review/decision]))
          "no synthesized review decision"))))

;------------------------------------------------------------------------------ Fixtures
(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource phase-test-config-resource]
        (f))
      (finally
        (phase/reset-phase-loader!)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.review-reviewer-failure-test)
  :leave-this-here)
