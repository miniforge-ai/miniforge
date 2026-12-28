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
(ns ai.miniforge.workflow.context-test
  "Tests for execution-context construction."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.workflow.checkpoint-store-records :as records]
   [ai.miniforge.workflow.context :as context]))

;------------------------------------------------------------------------------ Layer 0

;; Passthrough options
(deftest ^{:stratum 0} correlation-id-is-a-passthrough-option-test
  (testing ":workflow-run/correlation-id is copied from opts onto the context so
            run-chain's threaded id reaches the lifecycle events"
    (is (some #{:workflow-run/correlation-id}
              context/execution-passthrough-option-keys)
        "registered as a passthrough key")
    (let [selected (#'context/passthrough-option-values
                    {:workflow-run/correlation-id :corr
                     :llm-backend :claude
                     :not-a-passthrough-key :dropped})]
      (is (= :corr (:workflow-run/correlation-id selected))
          "carried through")
      (is (not (contains? selected :not-a-passthrough-key))
          "non-passthrough keys are dropped"))))

(def ^{:stratum 0} ^:private pr-choice-workflow
  "A workflow of one phase and a terminal one."
  {:workflow/id :pr-choice
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :plan :on-success :done} {:phase :done :terminal? true}]})

(defn- ^{:stratum 0} failed-snapshot
  "The machine snapshot of CTX once its attempt has failed."
  [ctx]
  (records/build-machine-snapshot (context/transition-execution ctx :phase/fail)))

(deftest ^{:stratum 0} judge-verdicts-belong-to-one-run-test
  (let [workflow {:workflow/id :verdicts :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase :plan :on-success :done} {:phase :done :terminal? true}]}
        started  (context/create-context workflow {} {})
        snapshot (records/build-machine-snapshot started)
        restored (context/restore-context workflow {} snapshot {} {})]
    (testing "given a new run and a resumed one → each starts with its own empty store of verdicts"
      (is (= [{} {}] (mapv (comp deref :execution/judge-verdicts) [started restored])))
      (is (not (identical? (:execution/judge-verdicts started) (:execution/judge-verdicts restored)))))
    (testing "given a checkpoint of the run → the store is not in it"
      (is (not (contains? snapshot :execution/judge-verdicts))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} snapshot-of
  "The machine snapshot of a new run of `pr-choice-workflow` started with
   OPTS."
  [opts]
  (records/build-machine-snapshot (context/create-context pr-choice-workflow {} opts)))

(defn- ^{:stratum 1} resumed
  "The context a resume of SNAPSHOT starts from, given OPTS."
  [snapshot opts]
  (context/restore-context pr-choice-workflow {} snapshot {} opts))

(deftest ^{:stratum 1} new-context-of-a-resume-takes-the-pr-opt-out-test
  (let [recorded {:resume-machine-snapshot {:execution/create-pr? false}}]
    (doseq [results [{} {:resume-phase-results nil}]
            choice  [{} {:create-pr? true}]]
      (testing (str "given a resume with no phase results " results " and options " choice " → no PRs, and the snapshot records it")
        (let [ctx (context/create-context pr-choice-workflow {} (merge recorded results choice))]
          (is (false? (get-in ctx [:execution/opts :create-pr?])))
          (is (false? (:execution/create-pr? (records/build-machine-snapshot ctx)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} snapshot-records-only-a-pr-opt-out-test
  (let [restricted  (snapshot-of {:create-pr? false})
        default-run (snapshot-of {})]
    (testing "given a run whose options turn PRs off → the snapshot records it, without the options"
      (is (false? (:execution/create-pr? restricted)))
      (is (not (contains? restricted :execution/opts))))
    (testing "given a run with no option, or with PRs on → the snapshot records nothing"
      (is (not (contains? default-run :execution/create-pr?)))
      (is (not (contains? (snapshot-of {:create-pr? true}) :execution/create-pr?))))))

(deftest ^{:stratum 2} resume-takes-the-pr-opt-out-from-the-snapshot-test
  (let [restricted (snapshot-of {:create-pr? false})
        unrecorded (snapshot-of {})]
    (doseq [opts [{} {:create-pr? true}]]
      (testing (str "given a snapshot that records the opt-out, resumed with " opts " → no PRs, and the next snapshot records it")
        (let [ctx (resumed restricted opts)]
          (is (false? (get-in ctx [:execution/opts :create-pr?])))
          (is (false? (:execution/create-pr? (records/build-machine-snapshot ctx)))))))
    (testing "given a snapshot that records nothing → the resume sets no option, and the next snapshot records nothing"
      (let [ctx (resumed unrecorded {})]
        (is (not (contains? (:execution/opts ctx) :create-pr?)))
        (is (not (contains? (records/build-machine-snapshot ctx) :execution/create-pr?)))))
    (testing "given a snapshot that records nothing, resumed with PRs off → the next snapshot records it"
      (let [ctx (resumed unrecorded {:create-pr? false})]
        (is (false? (get-in ctx [:execution/opts :create-pr?])))
        (is (false? (:execution/create-pr? (records/build-machine-snapshot ctx))))))))

(deftest ^{:stratum 2} failed-attempt-keeps-the-pr-opt-out-test
  (let [first-attempt  (context/create-context pr-choice-workflow {} {:create-pr? false})
        new-attempt    {:resume-reset-terminal? true}
        second-attempt (resumed (failed-snapshot first-attempt) new-attempt)
        asking-for-prs (assoc new-attempt :create-pr? true)
        third-attempt  (resumed (failed-snapshot second-attempt) asking-for-prs)]
    (testing "given a failed run that opened no PRs → its snapshot is failed and records the opt-out"
      (is (= :failed (:execution/status (failed-snapshot first-attempt))))
      (is (false? (:execution/create-pr? (failed-snapshot first-attempt)))))
    (testing "given the next attempt → it runs, and opens no PRs"
      (is (= :running (:execution/status second-attempt)))
      (is (false? (get-in second-attempt [:execution/opts :create-pr?]))))
    (testing "given a third attempt asked to open PRs → it opens none"
      (is (false? (get-in third-attempt [:execution/opts :create-pr?]))))))
