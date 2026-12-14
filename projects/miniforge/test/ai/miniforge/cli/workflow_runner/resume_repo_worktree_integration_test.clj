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
(ns ai.miniforge.cli.workflow-runner.resume-repo-worktree-integration-test
  "Integration test (real git and filesystem): a run whose worktree was cut
   from another repository than the working directory's is resumed in that
   repository. Real runner, worktree executor, event files and checkpoint."
  (:require
   [ai.miniforge.cli.main.commands.resume :as sut]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.repo-worktree-support :as support]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.workflow.interface :as workflow]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} probe-workflow
  {:workflow/id support/probe-phase
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase support/probe-phase}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-probe-workflow!
  "Run `probe-workflow` as run `run-id`, ending its phase with `status`,
   with the runner options in `opts`."
  [run-id status opts]
  (with-redefs [support/probe-status status]
    (workflow/run-pipeline probe-workflow {}
                           (merge {:workflow-id run-id
                                   :event-stream (es/create-event-stream)
                                   :execution-mode :local}
                                  opts))))

(defn ^{:stratum 1} resume!
  [run-id home]
  (with-redefs [sut/events-dir (support/events-dir home)
                sut/load-workflow (constantly {:workflow probe-workflow})
                execution-mode/allowed-mode! (constantly :local)]
    (with-out-str
      (sut/resume-workflow (str run-id) {:quiet true}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-resumed-run-gets-its-worktree-from-the-repository-it-ran-in-test
  (fs/with-temp-dir [root {:prefix "mf-resume-repo-"}]
    (let [run-repo (support/init-repo! (fs/path root "run-repo") support/source-file "{}")
          cwd-repo (support/init-repo! (fs/path root "cwd-repo") "seed.edn" "{}")
          home (str (fs/create-dirs (fs/path root "home")))
          run-id (random-uuid)]
      (reset! support/observed [])
      (support/with-throwaway-host home cwd-repo
        (fn []
          (run-probe-workflow! run-id :failed {:repo-path run-repo})
          (resume! run-id home)))
      (is (= 2 (count @support/observed)) "the probe phase ran in the run and in its resume")
      (let [{:keys [common-dir branch source-present?]} (last @support/observed)]
        (testing "given a run in another repository → its resume's worktree is in that repository"
          (is (= (support/canonical (fs/path run-repo ".git")) common-dir))
          (is source-present?))
        (testing "given a run in another repository → its resume's task branch is created there"
          (is (str/starts-with? (str branch) support/task-branch-prefix))
          (is (some #{branch} (support/task-branches run-repo)))))
      (testing "given a run in another repository → the working directory's repository gets no task branch"
        (is (empty? (support/task-branches cwd-repo)))))))
