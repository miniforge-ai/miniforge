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
(ns ai.miniforge.cli.workflow-runner.resume-from-spec-test
  "`resume-workflow-from-spec!` reruns the spec with the checkpoint's
   completed tasks, artifacts and branch-registry entries."
  (:require
   [ai.miniforge.cli.workflow-runner :as sut]
   [ai.miniforge.workflow.interface.resume :as workflow-resume]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-spec-resume-passes-the-restored-branches
  (testing "given a checkpoint with a completed task and its entry → the
            rerun's execution opts carry the task, artifacts and entry"
    (let [seen     (atom nil)
          branches {:a {:branch "task/env-a" :pr-branch nil :commit-sha "c0ffee"}}]
      (with-redefs [workflow-resume/resume-context
                    (fn [_] {:pre-completed-ids #{:a} :pre-completed-artifacts [{:artifact/id "x"}]
                             :pre-completed-branches branches})
                    sut/run-workflow-from-spec! (fn [_ opts] (reset! seen (:execution-opts opts)) :ran)]
        (is (= :ran (sut/resume-workflow-from-spec! (str (random-uuid)) {} {:quiet true})))
        (is (= {:pre-completed-dag-tasks #{:a}
                :pre-completed-artifacts [{:artifact/id "x"}]
                :pre-completed-dag-branches branches}
               @seen))))))
