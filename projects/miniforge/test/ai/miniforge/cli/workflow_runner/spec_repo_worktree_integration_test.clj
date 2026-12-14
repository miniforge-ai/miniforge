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
(ns ai.miniforge.cli.workflow-runner.spec-repo-worktree-integration-test
  "Integration test (real git and filesystem): a spec in another repository
   than the working directory's gets its worktrees and task branches from the
   spec's repository, for the run itself and for each task of its plan. Real
   CLI context, runner and worktree executor."
  (:require
   [ai.miniforge.cli.workflow-runner :as sut]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.gc-hooks :as gc-hooks]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.provenance :as provenance]
   [ai.miniforge.cli.workflow-runner.repo-worktree-support :as support]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as spec-kanban]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plan-task-id #uuid "0b5e7a3c-5f0e-4c55-9a43-1d7f6f0a2c11")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-spec!
  "Run a spec whose source dir is `source-dir` through
   `run-workflow-from-spec!`, with the collaborators that print, move the
   spec or check the host stubbed."
  [source-dir]
  (let [workflow {:workflow/id support/probe-phase
                  :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase :plan} {:phase support/probe-phase}]}
        spec {:spec/title "probe"
              :spec/workflow-type support/probe-phase
              :spec/source-dir source-dir
              ;; A plan in the spec: the plan phase calls no agent.
              :spec/raw-data {:plan/tasks [{:task/id plan-task-id
                                            :task/description "probe"
                                            :task/type :implement
                                            :task/dependencies []}]}}]
    (with-redefs [gc-hooks/run-gc-pass-best-effort! (constantly nil)
                  gc-hooks/enqueue-workflow-gc-best-effort! (constantly nil)
                  execution-mode/allowed-mode! (constantly :local)
                  setup/load-or-create-workflow (constantly workflow)
                  sandbox/infer-repo-url (constantly nil)
                  execution/create-artifact-store (constantly nil)
                  display/start-progress! (constantly (constantly nil))
                  dashboard/print-dashboard-status! (constantly nil)
                  provenance/print-runtime-provenance! (constantly nil)
                  preflight/run-backend-preflight! (constantly nil)
                  spec-kanban/start-spec! (fn [input _provenance] [nil input])
                  spec-kanban/finish-spec! (constantly nil)
                  sut/trigger-meta-loop-after-workflow! (constantly nil)]
      (with-out-str
        (sut/run-workflow-from-spec! spec {:quiet true})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-spec-in-another-repository-gets-its-worktrees-from-it-test
  (fs/with-temp-dir [root {:prefix "mf-spec-repo-"}]
    (let [spec-repo (support/init-repo! (fs/path root "spec-repo") support/source-file "{}")
          cwd-repo (support/init-repo! (fs/path root "cwd-repo") "seed.edn" "{}")
          source-dir (str (fs/parent (fs/path spec-repo support/source-file)))
          home (str (fs/create-dirs (fs/path root "home")))
          spec-git-dir (support/canonical (fs/path spec-repo ".git"))]
      (reset! support/observed [])
      (support/with-throwaway-host home cwd-repo #(run-spec! source-dir))
      (is (= [plan-task-id nil] (mapv :task-id @support/observed))
          "the plan task's sub-workflow ran the probe phase, then the spec's own run did")
      (doseq [{:keys [task-id common-dir branch source-present?]} @support/observed
              :let [run (if task-id "a task of its plan" "its own run")]]
        (testing (str "given a spec in another repository → the worktree of " run " is in that repository")
          (is (= spec-git-dir common-dir))
          (is source-present?))
        (testing (str "given a spec in another repository → the task branch of " run " is created there")
          (is (str/starts-with? (str branch) support/task-branch-prefix))
          (is (some #{branch} (support/task-branches spec-repo)))))
      (testing "given a spec in another repository → the working directory's repository gets no task branch"
        (is (empty? (support/task-branches cwd-repo)))))))
