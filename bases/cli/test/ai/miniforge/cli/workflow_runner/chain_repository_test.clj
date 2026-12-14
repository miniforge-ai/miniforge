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
(ns ai.miniforge.cli.workflow-runner.chain-repository-test
  "Which repository `mf chain run` hands the chain engine, whose steps are
   cut from it."
  (:require
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner.chain :as sut]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.context-git :as context-git]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.workflow.interface :as workflow]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private cwd-repository "/cwd-repo")

(def ^{:stratum 0} ^:private spec-repository "/spec-repo")

(defn- ^{:stratum 0} git-info-of
  "Stand-in for `get-git-info`: the branch is the repository's own path."
  [repository]
  {:git-branch repository :git-commit "abc1234"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-chain
  "Run a chain with `opts`, its collaborators stubbed; `repositories` maps a
   path to the root of the repository holding it. Returns the :input and the
   :context the chain engine was given."
  [opts repositories]
  (let [given (atom nil)
        stream (es/create-event-stream {:sinks []})]
    (with-redefs [workflow/load-chain (constantly {:chain {:chain/steps []}})
                  workflow/run-chain (fn [_definition input context]
                                       (reset! given {:input input :context context})
                                       {:execution/status :completed})
                  worktree/worktree-root (fn
                                           ([] cwd-repository)
                                           ([path] (get repositories path)))
                  context-git/get-git-info git-info-of
                  context/create-llm-client (constantly nil)
                  context/create-workflow-context #(select-keys % [:source-dir])
                  execution-mode/allowed-mode! (constantly :local)
                  es/create-event-stream (fn [& _] stream)
                  supervisory/attach! (constantly nil)
                  correlator/attach! (constantly nil)
                  display/start-progress! (constantly (constantly nil))
                  dashboard/print-dashboard-status! (constantly nil)
                  preflight/run-backend-preflight! (constantly nil)
                  control/register-workflow-control! (constantly nil)
                  control/release-workflow-control! (constantly nil)]
      (sut/run-chain! :some-chain (assoc opts :quiet true))
      @given)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-chain-runs-in-the-repository-holding-its-spec-test
  (fs/with-temp-dir [dir {:prefix "chain-spec-"}]
    (let [spec (str (fs/path dir "task.spec.edn"))
          in-repository {spec spec-repository}]
      (spit spec "{}")
      (testing "given a spec in a repository → the chain's context and input name that repository"
        (let [{:keys [context input]} (run-chain {:spec spec} in-repository)]
          (is (= {:source-dir spec-repository :repo-path spec-repository} context))
          (is (= spec-repository (get-in input [:context :git-branch])))))
      (testing "given a spec in no repository → the working directory's, the runner's default"
        (let [{:keys [context input]} (run-chain {:spec spec} {})]
          (is (= {:source-dir nil} context))
          (is (= cwd-repository (get-in input [:context :git-branch])))))
      (testing "given inline JSON, which wins over the spec → the working directory's"
        (let [{:keys [context input]} (run-chain {:spec spec :input-json "{\"task\":\"x\"}"} in-repository)]
          (is (= {:source-dir nil} context))
          (is (= {:task "x"} input)))))))
