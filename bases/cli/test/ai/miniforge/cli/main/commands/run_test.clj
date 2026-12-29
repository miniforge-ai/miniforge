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
(ns ai.miniforge.cli.main.commands.run-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.resume :as resume]
   [ai.miniforge.cli.main.commands.run :as sut]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.spec-parser :as spec-parser]
   [ai.miniforge.cli.workflow-runner :as workflow-runner]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-spec-captured
  "Run `run-spec-workflow` on a stub spec with `opts` and return what it
   handed the workflow runner: `{:spec ... :opts ...}`."
  [opts]
  (let [captured (atom nil)]
    (with-redefs [display/print-info (fn [& _])
                  messages/t (fn
                               ([k] (name k))
                               ([k _] (name k)))
                  spec-parser/parse-spec-file (fn [_]
                                                {:spec/title "Behavioral Verification"})
                  spec-parser/validate-spec (fn [_]
                                              {:valid? true})
                  workflow-runner/run-workflow-from-spec! (fn [spec run-opts]
                                                            (reset! captured {:spec spec :opts run-opts})
                                                            :ok)]
      (#'sut/run-spec-workflow "/tmp/behavioral.md" opts))
    @captured))

(deftest ^{:stratum 0} detect-input-type-and-markdown-spec-regression-test
  (testing "markdown-spec? recognizes markdown spec files"
    (is (true? (#'sut/markdown-spec? "/tmp/behavioral.md")))
    (is (true? (#'sut/markdown-spec? "/tmp/behavioral.markdown")))
    (is (false? (#'sut/markdown-spec? "/tmp/behavioral.yaml"))))

  (testing "detect-input-type classifies markdown and workflow inputs consistently"
    (let [spec-type (#'sut/detect-input-type {:spec/title "Behavioral Verification"})
          dag-type (#'sut/detect-input-type {:dag-id :behavioral-monitor})
          plan-type (#'sut/detect-input-type {:plan/id :behavioral-plan})]
      (is (= :spec spec-type))
      (is (= :dag dag-type))
      (is (= :plan plan-type)))))

(deftest ^{:stratum 0} test-a-resume-with-a-max-time-is-refused
  (testing "given mf run --resume with --max-time → exit 1, and nothing is resumed"
    (let [resumed (atom 0)
          code    (atom nil)]
      (with-redefs [resume/resume-workflow       (fn [& _] (swap! resumed inc) {:execution/status :completed})
                    resume/print-resume-failure  (fn [& _] nil)
                    shared/exit!                 (fn [c] (reset! code c) nil)]
        (sut/run-cmd {:resume (str (random-uuid)) :max-time "90m"}))
      (is (= [1 0] [@code @resumed])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} run-spec-workflow-propagates-worktree-into-execution-opts-test
  (testing "--worktree becomes authoritative execution worktree metadata"
    (let [{:keys [spec opts]} (run-spec-captured {:worktree "/tmp/custom-worktree"})]
      (is (= {:worktree-path "/tmp/custom-worktree"}
             (:execution-opts opts)))
      (is (= "/tmp"
             (:spec/source-dir spec))
          "source-dir should stay anchored to the spec's repo, not the execution worktree"))))

(deftest ^{:stratum 1} run-spec-workflow-no-pr-opens-no-pr-test
  (testing "--no-pr tells the run to open no PR"
    (is (= {:create-pr? false}
           (:execution-opts (:opts (run-spec-captured {:no-pr true}))))))
  (testing "without it the run's options leave the PR choice to the workflow"
    (is (not (contains? (:opts (run-spec-captured {})) :execution-opts)))))

(deftest ^{:stratum 1} test-a-runs-max-time-reaches-the-workflow-runner
  (testing "given --max-time 90m → the workflow runner gets it as given"
    (is (= "90m" (:max-time (:opts (run-spec-captured {:max-time "90m"}))))))
  (testing "given none → the runner's options have no :max-time"
    (is (not (contains? (:opts (run-spec-captured {})) :max-time)))))
