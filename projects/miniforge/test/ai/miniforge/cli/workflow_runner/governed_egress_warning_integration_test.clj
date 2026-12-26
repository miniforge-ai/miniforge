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
(ns ai.miniforge.cli.workflow-runner.governed-egress-warning-integration-test
  "Integration test: about half a second per run, the CLI's whole path for
   a spec plus git calls for the stubbed worktree and capsule. A governed
   `mf run` prints its capsule's open-egress warning (N11-delta-2 EG.41) on
   stderr once, with or without --sandbox: the progress subscriber exists
   before the runner's environment step publishes it. Runs
   `run-workflow-from-spec!` through `spec-run-harness` with the real
   `start-progress!` and the runner's own `acquire-environment`; the
   container runtime is stubbed."
  (:require
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as clone-target]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.runner-preparation :as preparation]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} capsule "miniforge-task-abcd1234")

(def ^{:stratum 0} capsule-executor
  "The TaskExecutor `mf run --sandbox` prepares. The run only checks that
   it is one and reads its type."
  (reify dag/TaskExecutor (executor-type [_] :docker)))

(defn ^{:stratum 0} acquiring-pipeline
  "A pipeline that runs the runner's environment step, as `run-pipeline`
   does before any phase, then completes."
  [workflow input opts]
  (preparation/acquire-environment workflow input opts)
  {:execution/status :completed})

(defn ^{:stratum 0} acquire-open-capsule
  "dag/acquire-environment! for a runtime whose capsule, `capsule-id`,
   reports open egress. A worktree executor gets a worktree."
  [capsule-id executor _task-id _config]
  (dag/ok (if (= :worktree executor)
            {:environment-id "worktree" :workdir "/fixture/worktree" :metadata {}}
            {:environment-id capsule-id :workdir "/workspace" :metadata {:egress/open? true}})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-governed!
  "Run a governed spec as `mf run` does, with `opts`. Returns its stderr."
  [opts]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (harness/run-spec! acquiring-pipeline
                         {#'execution-mode/allowed-mode! (constantly :governed)
                          #'display/start-progress! display/start-progress!
                          #'sandbox/infer-repo-url (constantly "https://github.com/o/r.git")
                          #'clone-target/infer-repo-url (constantly "https://github.com/o/r.git")
                          #'clone-target/infer-branch (constantly "main")
                          #'dag/create-executor-registry identity
                          #'dag/select-executor (fn [registry & _] (if (contains? registry :worktree) :worktree :capsule))
                          #'dag/executor-type identity
                          #'dag/prepare-runtime-executor! (constantly (dag/ok {:executor capsule-executor}))
                          #'dag/acquire-environment! (partial acquire-open-capsule capsule)
                          #'dag/release-environment! (constantly (dag/ok {}))}
                         {:spec {:spec/title "t" :spec/workflow-type :quick-fix}
                          :opts opts}))
    (str err)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-governed-run-prints-its-open-egress-warning-once-test
  (doseq [opts [{:quiet false} {:quiet false :sandbox true}]]
    (testing (str "a governed run with " (pr-str opts) " → its capsule's warning on stderr, once")
      (let [warning (messages/t :workflow-runner/capsule-open-egress {:capsule capsule})
            lines (filterv #(str/includes? % warning) (str/split-lines (run-governed! opts)))]
        (is (= 1 (count lines)) (pr-str opts))))))
