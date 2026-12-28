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
(ns ai.miniforge.cli.main.commands.resume-no-pr-test
  "A resumed run opens no PRs when the run it resumes opened none, or when
   the resume is given `--no-pr`."
  (:require [ai.miniforge.automation-edge-correlator.interface :as correlator]
            [ai.miniforge.cli.main :as main]
            [ai.miniforge.cli.main.commands.resume :as sut]
            [ai.miniforge.cli.main.commands.shared :as shared]
            [ai.miniforge.cli.main.display :as display]
            [ai.miniforge.cli.workflow-runner.context :as context]
            [ai.miniforge.cli.workflow-runner.control :as control]
            [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.supervisory-state.interface :as supervisory]
            [ai.miniforge.workflow-resume.interface :as wr]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private two-phase-workflow
  {:workflow {:workflow/id :canonical-sdlc
              :workflow/version "1.0.0"
              :workflow/pipeline [{:phase :plan} {:phase :implement}]}})

(def ^{:stratum 0} ^:private no-prs
  "What the machine snapshot of a run started with `--no-pr` records."
  {:execution/create-pr? false})

(defn- ^{:stratum 0} recorded-run
  "What the resume component gives for a run that completed :plan, its
   machine snapshot holding SNAPSHOT-FIELDS."
  [snapshot-fields]
  (let [snapshot (merge {:execution/id (random-uuid) :execution/mode :local} snapshot-fields)]
    {:completed-phases [:plan]
     :phase-results {:plan {:status :completed}}
     :event-count 1
     :completed-dag-tasks #{}
     :completed-dag-artifacts []
     :machine-snapshot snapshot
     :workflow-spec {:name "canonical-sdlc" :version "1.0.0"}}))

(defn- ^{:stratum 0} resume-with
  "A thunk that resumes a run through `resume-workflow`, given OPTS."
  [opts]
  #(sut/resume-workflow (str (random-uuid)) opts))

(defn- ^{:stratum 0} command
  "A thunk that runs the CLI with the arguments ARGS."
  [args]
  #(apply main/-main args))

(defn- ^{:stratum 0} keep-options!
  "Stands in for `run-pipeline`: keeps the options it is given in SEEN."
  [seen _workflow _input opts]
  (reset! seen opts)
  {:execution/status :completed})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pipeline-options
  "The options `run-pipeline` gets when the thunk RESUME! resumes the run
   RECORDED, with the runtime stubbed."
  [recorded resume!]
  (let [seen (atom nil)]
    (with-redefs [wr/reconstruct-context (constantly recorded)
                  context/create-llm-client (constantly :llm-client)
                  es/create-event-stream (constantly (es/create-event-stream {:sinks []}))
                  supervisory/attach! (constantly nil)
                  correlator/attach! (constantly nil)
                  control/register-workflow-control! (constantly nil)
                  control/release-workflow-control! (constantly nil)
                  display/print-info (constantly nil)
                  display/print-error (constantly nil)
                  shared/exit! (constantly nil)
                  sut/load-workflow (constantly two-phase-workflow)
                  sut/run-pipeline (partial keep-options! seen)]
      (resume!))
    @seen))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-resume-keeps-the-recorded-choice
  (testing "given a run whose snapshot records no PRs → the resumed run gets :create-pr? false"
    (is (false? (:create-pr? (pipeline-options (recorded-run no-prs) (resume-with {}))))))
  (testing "given a run whose snapshot records nothing → the resumed run gets no :create-pr?"
    (is (not (contains? (pipeline-options (recorded-run {}) (resume-with {})) :create-pr?)))))

(deftest ^{:stratum 2} a-rewind-keeps-the-recorded-choice
  (let [opts (pipeline-options (recorded-run no-prs) (resume-with {:from-phase :plan}))]
    (testing "given a rewind, which drops the snapshot → the resumed run still gets :create-pr? false"
      (is (nil? (:resume-machine-snapshot opts)))
      (is (false? (:create-pr? opts))))))

(deftest ^{:stratum 2} a-new-attempt-from-a-failed-run-keeps-the-recorded-choice
  (let [failed-run (recorded-run (assoc no-prs :execution/status :failed))
        opts (pipeline-options (assoc failed-run :failed? true) (resume-with {}))]
    (testing "given a failed run that opened no PRs → the new attempt gets :create-pr? false"
      (is (true? (:resume-reset-terminal? opts)))
      (is (false? (:create-pr? opts))))))

(deftest ^{:stratum 2} no-pr-on-the-resume-turns-prs-off
  (doseq [args [["resume" "wf-1" "--no-pr"]
                ["run" "spec.edn" "--resume" "wf-1" "--no-pr"]]]
    (testing (str "given " (pr-str args) " on a run that recorded nothing → :create-pr? false")
      (is (false? (:create-pr? (pipeline-options (recorded-run {}) (command args)))))))
  (testing "given neither the flag nor a record → no :create-pr?"
    (is (not (contains? (pipeline-options (recorded-run {}) (command ["resume" "wf-1"])) :create-pr?)))))

(comment ::resume-no-pr)
