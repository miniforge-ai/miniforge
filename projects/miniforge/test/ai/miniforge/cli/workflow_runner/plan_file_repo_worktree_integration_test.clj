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
(ns ai.miniforge.cli.workflow-runner.plan-file-repo-worktree-integration-test
  "Integration test (real git and filesystem): `mf run` on a plan file in
   another repository than the working directory's cuts each task's worktree
   from the plan file's repository, and merges a task's parents there. Real
   run command, orchestrator, runner and worktree executor."
  (:require
   [ai.miniforge.cli.main.commands.plan-executor :as plan-executor]
   [ai.miniforge.cli.main.commands.run :as sut]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.repo-worktree-support :as support]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} first-parent #uuid "0b5e7a3c-5f0e-4c55-9a43-1d7f6f0a2c11")

(def ^{:stratum 0} second-parent #uuid "1c6f8b4d-6a1f-4d66-8b54-2e8a7a1b3d22")

(def ^{:stratum 0} child #uuid "2d7a9c5e-7b2a-4e77-9c65-3f9b8b2c4e33")

(defn ^{:stratum 0} plan-task [task-id dependencies]
  {:task/id task-id
   :task/description "probe"
   :task/type :implement
   :task/dependencies dependencies})

(defn ^{:stratum 0} probe-workflow [plan-id]
  {:workflow/id (keyword (str "plan-exec-" plan-id))
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase support/probe-phase}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-file!
  "`mf run` the file at `path`. Returns the exit codes the command asked the
   process to end with, in order; a successful run asks for none."
  [path]
  (let [exits (atom [])]
    (with-redefs [plan-executor/build-execution-workflow probe-workflow
                  execution-mode/allowed-mode! (constantly :local)
                  shared/exit! (fn [code] (swap! exits conj code) nil)]
      (with-out-str
        (sut/run-cmd {:spec path :quiet true})))
    @exits))

(def ^{:stratum 1} plan
  {:plan/id "repo-worktree-probe"
   :plan/title "probe"
   :plan/tasks [(plan-task first-parent #{})
                (plan-task second-parent #{})
                (plan-task child #{first-parent second-parent})]})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-plan-file-in-another-repository-gets-its-worktrees-from-it-test
  (fs/with-temp-dir [root {:prefix "mf-plan-repo-"}]
    (let [plan-repo (support/init-repo! (fs/path root "plan-repo") support/source-file (pr-str plan))
          cwd-repo (support/init-repo! (fs/path root "cwd-repo") "seed.edn" "{}")
          home (str (fs/create-dirs (fs/path root "home")))]
      (reset! support/observed [])
      (is (empty? (support/with-throwaway-host home cwd-repo
                    #(run-file! (str (fs/path plan-repo support/source-file)))))
          "the run succeeded: it asked for no exit code")
      (is (= #{first-parent second-parent child} (set (map :task-id @support/observed)))
          "every task of the plan ran the probe phase")
      (doseq [{:keys [common-dir branch source-present?]} @support/observed]
        (testing "given a plan file in another repository → a task's worktree is in that repository"
          (is (= (support/canonical (fs/path plan-repo ".git")) common-dir))
          (is source-present?))
        (testing "given a plan file in another repository → the task's branch is created there"
          (is (str/starts-with? (str branch) support/task-branch-prefix))
          (is (some #{branch} (support/task-branches plan-repo)))))
      (testing "given a task with two parents → its worktree holds both parents' work, merged there"
        (is (= #{(support/work-file first-parent) (support/work-file second-parent)}
               (:work-files (last @support/observed)))))
      (testing "given a plan file in another repository → the working directory's repository gets no task branch"
        (is (empty? (support/task-branches cwd-repo)))))))
