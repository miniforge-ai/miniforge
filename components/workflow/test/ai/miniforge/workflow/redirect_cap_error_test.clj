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
(ns ai.miniforge.workflow.redirect-cap-error-test
  "A run the redirect ceiling fails records why: one :max-redirects-exceeded
   error and a response-chain failure."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.fsm.interface :as fsm]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.execution-transition :as transition]
            [ai.miniforge.workflow.fsm :as workflow-fsm]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-defaults :as runner-defaults]
            [ai.miniforge.workflow.runner-failure-event :as failure-event]
            ;; loaded for its eager guard/action registration
            [ai.miniforge.workflow.standard-guards-and-actions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} repair-requested
  "A work failure: the guarded :phase/fail array redirects it while the
   redirect budget lasts."
  {:type :phase/fail :phase/verdict :repair-requested})

(def ^{:stratum 0} stagnated
  "A work-terminal failure: :verdict/terminal? routes it to :failed ahead
   of the budget guard."
  {:type :phase/fail :phase/verdict :stagnated})

(def ^{:stratum 0} self-repair-workflow
  "A one-phase pipeline whose failures redirect to the same phase."
  {:workflow/id :redirect-cap-test
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :implement :on-fail :implement}]})

(def ^{:stratum 0} company-workflow
  "A company's own phases: a failed check goes back to the draft, and a
   failed publish goes on to an undo phase that never returns."
  {:workflow/id :redirect-cap-company-test
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :acme/draft}
                       {:phase :acme/check :on-fail :acme/draft}
                       {:phase :acme/publish :on-fail :acme/undo :on-success :done}
                       {:phase :acme/undo}
                       {:phase :done}]})

(defn- ^{:stratum 0} execution-ctx
  "Execution context at the start of WORKFLOW."
  [workflow]
  (let [machine (workflow-fsm/compile-execution-machine workflow)
        state   (workflow-fsm/start-execution machine (workflow-fsm/initialize-execution machine))]
    {:execution/fsm-machine machine
     :execution/fsm-state state
     :execution/redirect-count 0
     :execution/errors []
     :execution/response-chain (response/create :redirect-cap-test)}))

(defn- ^{:stratum 0} apply-event
  "Apply EVENT the way the runner does. The failure-path stub marks the
   context, so a test can see whether that path ran."
  [ctx event]
  (transition/apply-phase-transition ctx event [] identity
                                     #(assoc % :test/transition-to-failed-called? true)))

(defn- ^{:stratum 0} fsm-state-id
  [ctx]
  (workflow-fsm/current-state (:execution/fsm-state ctx)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fail-after-redirects
  "Apply N repair-requested failures to a fresh self-repair context."
  [n]
  (reduce apply-event (execution-ctx self-repair-workflow) (repeat n repair-requested)))

(defn- ^{:stratum 1} reject-drafts
  "Draft N times in WORKFLOW, each rejected by the check, from a fresh context.
   The check's failure carries no verdict: a phase need not know them."
  [workflow n]
  (reduce apply-event (execution-ctx workflow)
          (mapcat (constantly [:phase/succeed :phase/fail]) (range n))))

(deftest ^{:stratum 1} test-terminal-verdict-is-not-reported-as-the-cap
  (testing "given a work-terminal verdict → the run fails on its own guard without the cap's error"
    (let [out (apply-event (execution-ctx self-repair-workflow) stagnated)]
      (is (= :failed (fsm-state-id out)))
      (is (nil? (:redirects-spent? (fsm/context (:execution/fsm-state out)))))
      (is (empty? (:execution/errors out))))))

(deftest ^{:stratum 1} test-a-company-phase-can-retry-itself
  (testing "given :on-fail names the phase itself → the failure is a counted redirect, not an invalid transition"
    (let [workflow (assoc company-workflow :workflow/pipeline
                          [{:phase :acme/draft :on-fail :acme/draft}])
          out (apply-event (execution-ctx workflow) :phase/fail)]
      (is (= :phase-0-draft (fsm-state-id out)))
      (is (= 1 (:execution/redirect-count out)))
      (is (empty? (:execution/errors out))))))

(deftest ^{:stratum 1} test-a-company-phase-can-use-the-failure-verdicts
  (let [at-check (apply-event (execution-ctx company-workflow) :phase/succeed)]
    (testing "given a terminal verdict → the run ends instead of going back"
      (is (= :failed (fsm-state-id (apply-event at-check stagnated)))))
    (testing "given an infrastructure verdict → the same phase runs again, outside the redirect budget"
      (let [out (apply-event at-check {:type :phase/fail :phase/verdict :phase/timeout})]
        (is (= :phase-1-check (fsm-state-id out)))
        (is (= 0 (:execution/redirect-count out)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-redirect-cap-records-its-error
  (let [max-redirects (runner-defaults/max-redirects)
        out (fail-after-redirects (inc max-redirects))
        error (first (:execution/errors out))
        chain (:execution/response-chain out)]
    (testing "given one failure past the redirect budget → the budget guard fails the run"
      (is (= :failed (fsm-state-id out)))
      (is (= :failed (:execution/status out)))
      (is (= max-redirects (:execution/redirect-count out)))
      (is (true? (:redirects-spent? (fsm/context (:execution/fsm-state out)))))
      (is (nil? (:test/transition-to-failed-called? out))
          "the machine is already :failed; no second failure path runs"))
    (testing "given the budget guard failed the run → one max-redirects error with its messages"
      (is (= [:max-redirects-exceeded] (mapv :type (:execution/errors out))))
      (is (= (messages/t :status/max-redirects-hit {:max-redirects max-redirects})
             (:message error)))
      (is (= :anomalies.workflow/max-redirects-exceeded
             (get-in error [:anomaly :anomaly/category])))
      (is (= (messages/system :anomaly/max-redirects-exceeded {:max-redirects max-redirects})
             (get-in error [:anomaly :anomaly/message]))))
    (testing "given the budget guard failed the run → the response chain records it with the redirect count"
      (is (response/failed? chain))
      (is (= :anomalies.workflow/max-redirects-exceeded (response/last-anomaly chain)))
      (is (= {:redirect-count max-redirects} (response/last-response chain))))
    (testing "given the budget guard failed the run → the failure event classifies it as resource exhaustion"
      (is (= :failure.class/resource
             (get-in (failure-event/data out) [:options :failure/class]))))))

(deftest ^{:stratum 2} test-redirects-within-the-budget-record-no-error
  (testing "given exactly the budgeted redirects → the run continues with no error"
    (let [out (fail-after-redirects (runner-defaults/max-redirects))]
      (is (= (runner-defaults/max-redirects) (:execution/redirect-count out)))
      (is (not= :failed (fsm-state-id out)))
      (is (empty? (:execution/errors out)))
      (is (response/succeeded? (:execution/response-chain out))))))

(deftest ^{:stratum 2} test-company-phases-have-the-same-limit
  (let [max-redirects (runner-defaults/max-redirects)]
    (testing "given a company's phase fails within the budget → the run goes back to its draft"
      (let [out (reject-drafts company-workflow max-redirects)]
        (is (= :phase-0-draft (fsm-state-id out)))
        (is (= max-redirects (:execution/redirect-count out)))
        (is (empty? (:execution/errors out)))))
    (testing "given one failure past the budget → the run fails and says why"
      (let [out (reject-drafts company-workflow (inc max-redirects))]
        (is (= :failed (fsm-state-id out)))
        (is (= [:max-redirects-exceeded] (mapv :type (:execution/errors out))))))))

(deftest ^{:stratum 2} test-a-final-undo-phase-always-runs
  (testing "given a redirect that cannot come back → neither a spent budget nor a terminal verdict skips it"
    (doseq [publish [:acme/publish :release]
            failure [:phase/fail repair-requested stagnated]]
      (let [workflow (assoc-in company-workflow [:workflow/pipeline 2 :phase] publish)
            at-publish (reduce apply-event
                               (reject-drafts workflow (runner-defaults/max-redirects))
                               [:phase/succeed :phase/succeed])
            out (apply-event at-publish failure)]
        (is (= :phase-3-undo (fsm-state-id out)) (pr-str publish failure))
        (is (= (runner-defaults/max-redirects) (:execution/redirect-count out)))
        (is (empty? (:execution/errors out)))))))

(comment
  (fail-after-redirects (inc (runner-defaults/max-redirects))))
