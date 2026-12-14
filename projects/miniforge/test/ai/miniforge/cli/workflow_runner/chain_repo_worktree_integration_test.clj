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
(ns ai.miniforge.cli.workflow-runner.chain-repo-worktree-integration-test
  "Integration test (real git and filesystem): `mf chain run` with a spec in
   another repository than the working directory's cuts each step's worktree
   from the spec's repository. Real chain runner, chain engine, workflow
   runner and worktree executor."
  (:require
   [ai.miniforge.cli.workflow-runner.chain :as sut]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.repo-worktree-support :as support]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow.loader :as loader]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} probe-chain
  {:chain/id :repo-worktree-chain
   :chain/version "1.0.0"
   :chain/description "probe"
   :chain/steps [{:step/id :first :step/workflow-id support/probe-phase}
                 {:step/id :second :step/workflow-id support/probe-phase}]})

(def ^{:stratum 0} probe-workflow
  {:workflow/id support/probe-phase
   :workflow/version "1.0.0"
   :workflow/pipeline [{:phase support/probe-phase}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-chain! [spec]
  (with-redefs [workflow/load-chain (constantly {:chain probe-chain})
                loader/load-workflow (constantly {:workflow probe-workflow})
                execution-mode/allowed-mode! (constantly :local)
                display/start-progress! (constantly (constantly nil))
                dashboard/print-dashboard-status! (constantly nil)
                preflight/run-backend-preflight! (constantly nil)]
    (with-out-str
      (sut/run-chain! (:chain/id probe-chain) {:spec spec :quiet true}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-chain-on-a-spec-in-another-repository-gets-its-worktrees-from-it-test
  (fs/with-temp-dir [root {:prefix "mf-chain-repo-"}]
    (let [spec-repo (support/init-repo! (fs/path root "spec-repo") support/source-file "{}")
          cwd-repo (support/init-repo! (fs/path root "cwd-repo") "seed.edn" "{}")
          home (str (fs/create-dirs (fs/path root "home")))]
      (reset! support/observed [])
      (support/with-throwaway-host home cwd-repo
        #(run-chain! (str (fs/path spec-repo support/source-file))))
      (is (= (count (:chain/steps probe-chain)) (count @support/observed))
          "every step of the chain ran the probe phase")
      (doseq [{:keys [common-dir branch source-present?]} @support/observed]
        (testing "given a spec in another repository → a step's worktree is in that repository"
          (is (= (support/canonical (fs/path spec-repo ".git")) common-dir))
          (is source-present?))
        (testing "given a spec in another repository → the step's task branch is created there"
          (is (str/starts-with? (str branch) support/task-branch-prefix))
          (is (some #{branch} (support/task-branches spec-repo)))))
      (testing "given a spec in another repository → the working directory's repository gets no task branch"
        (is (empty? (support/task-branches cwd-repo)))))))
