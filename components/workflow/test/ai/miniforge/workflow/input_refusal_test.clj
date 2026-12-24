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
(ns ai.miniforge.workflow.input-refusal-test
  "A fresh run whose admitted input a pipeline phase refuses, through its
   interceptor's `:refuse-input`, ends :failed before any phase runs. A
   resume is not checked."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.workflow.isolation-test-support :as isolation]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-environment :as runner-environment]
   [ai.miniforge.workflow.runner-preparation :as preparation]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refusing-phase
  "A test phase that refuses input naming no :ticket."
  :input-refusal-test-refusing)

(def ^{:stratum 0} ^:private refusal-message
  "The message of the test phase's refusal."
  "input names no ticket")

(def ^{:stratum 0} ^:private admitting-ticket
  "A ticket for the test phase's input. Input that names one is input the
   test phase accepts."
  "T-1")

(def ^{:stratum 0} ^:private entries
  "How many times the test phase was entered; reset by each run."
  (atom 0))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ticketless-refusal
  "The test phase's `:refuse-input`: an :invalid-input anomaly when `input`
   names no :ticket."
  [input]
  (when-not (:ticket input)
    (anomaly/anomaly :invalid-input refusal-message {})))

(defn- ^{:stratum 1} run-with
  "Run a two-phase workflow, the refusing phase then done, on `input`."
  [input]
  (reset! entries 0)
  (runner/run-pipeline {:workflow/id :input-refusal :workflow/version "1.0.0"
                        :workflow/pipeline [{:phase refusing-phase}
                                            {:phase phase-test-support/runner-test-done}]}
                       input
                       {:skip-lifecycle-events true}))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method refusing-phase
  [config]
  {:name ::refusing
   :config (phase/merge-with-defaults config)
   :refuse-input ticketless-refusal
   :enter (fn [context]
            (swap! entries inc)
            (phase/enter-context context refusing-phase :workflow-tester []
                                 {:tokens 1 :iterations 1 :time-seconds 1}
                                 (System/currentTimeMillis) nil))
   :leave (fn [context]
            (-> context
                (assoc-in [:phase :name] refusing-phase)
                (assoc-in [:phase :status] :completed)
                (assoc-in [:phase :result] {:status :completed})))
   :error (fn [context _] context)})

(deftest ^{:stratum 2} the-first-refusing-phase-gives-the-anomaly
  (let [pipeline [{:name ::open}
                  {:name ::refusing :refuse-input ticketless-refusal}
                  {:name ::later :refuse-input (constantly (anomaly/anomaly :invalid-input "later" {}))}]]
    (testing "given input two phases refuse → the first one's anomaly, in pipeline order"
      (is (= refusal-message (:anomaly/message (preparation/input-refusal pipeline {} {})))))
    (testing "given input no phase refuses → nil"
      (is (nil? (preparation/input-refusal (subvec pipeline 0 2) {:ticket admitting-ticket} {}))))
    (testing "given a resume → nil, whatever the input"
      (is (nil? (preparation/input-refusal pipeline {} {:resume-phase-results {}})))
      (is (nil? (preparation/input-refusal pipeline {} {:resume-machine-snapshot {}}))))))

(deftest ^{:stratum 2} a-refused-run-fails-before-any-phase-runs
  (testing "given input the phase refuses → :failed with the refusal's message, no phase entered"
    (let [result (run-with {:task "Test"})]
      (is (= :failed (:execution/status result)))
      (is (some #(= refusal-message (:message %)) (:execution/errors result)))
      (is (zero? @entries)))))

(deftest ^{:stratum 2} an-admitted-run-enters-the-phase
  (testing "given input the phase accepts → the phase runs"
    (run-with {:task "Test" :ticket admitting-ticket})
    (is (= 1 @entries))))

(phase/register-phase-defaults! refusing-phase {:phase refusing-phase :agent :workflow-tester
                                                :gates []
                                                :budget {:tokens 1 :iterations 1
                                                         :time-seconds 1}})

(use-fixtures :each
  phase-test-support/with-workflow-phase-test-support
  (fn [f]
    (with-redefs-fn {#'runner-environment/acquire-execution-environment! (fn [& _] nil)} f)))

;; Checkpoints, the run-owner lock and the worktree base go to throwaway
;; directories, never the developer's ~/.miniforge.
(use-fixtures :once isolation/with-isolated-host)

(comment ::input-refusal)
