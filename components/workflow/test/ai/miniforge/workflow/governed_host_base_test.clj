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
(ns ai.miniforge.workflow.governed-host-base-test
  "A governed DAG task's host worktree is cut from the run's spec branch,
   while its capsule keeps its parent's branch and merge parents
   (`task-sub-opts`, `governed-environment/host-worktree-config`)."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.configurable-dag :as configurable-dag]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-sub-workflow :as sub]
   [ai.miniforge.workflow.environment-records :as records]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.governed-environment :as governed]
   [ai.miniforge.workflow.runner-environment :as env]
   [ai.miniforge.workflow.runner-preparation :as prep]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-opts
  "A governed run's options, its spec branch `spec`."
  {:execution-mode :governed :branch "spec" :repo-path "."
   :executor-config {:docker {:image "docker.io/example/task:latest"}}})

(def ^{:stratum 0} ^:private workflow
  {:workflow/id :governed-dag :workflow/version "1.0.0" :workflow/pipeline [{:phase :plan}]})

(defn- ^{:stratum 0} acquired-configs
  "{:worktree config :capsule config}: what the task TASK-DEF of
   DAG-CONTEXT acquires its host worktree and its capsule with, through
   `task-sub-opts`, `runner-preparation/acquire-environment` and
   `governed-environment/acquire!`."
  [dag-context task-def]
  (let [seen     (atom {})
        acquire! governed/acquire!
        fns      {:create-registry (constantly ::registry)
                  :select-exec     (fn [_ & preferred] (if (seq preferred) ::worktree ::capsule))
                  :executor-type   (constantly :docker)}
        opts     (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
                   (sub/task-sub-opts dag-context task-def))]
    (with-redefs [config/user-config-requires-governed? (constantly false)
                  env/dag-executor-fns                  (constantly fns)
                  records/build                         (fn [executor _ _ env-config _]
                                                          (swap! seen assoc ({::worktree :worktree ::capsule :capsule} executor) env-config)
                                                          {:environment-id (name executor) :worktree-path "/w"})
                  governed/acquire!                     (fn [& args] (apply acquire! args) nil)]
      (prep/acquire-environment {:workflow/id :task} {} opts))
    @seen))

(def ^{:stratum 0} ^:private pushed
  "The registry entries of parents :a and :b, each at the commit it pushed."
  {:a {:branch "task/env-a" :commit-sha (apply str (repeat 40 "a"))}
   :b {:branch "task/env-b" :commit-sha (apply str (repeat 40 "b"))}})

(deftest ^{:stratum 0} test-the-host-worktree-config-is-cut-from-the-host-base
  (testing "given a config with a host base → the host base as :branch, without merge parents or the host base"
    (is (= {:branch "spec" :repo-path "."}
           (governed/host-worktree-config {:branch "task/env-a" :host-base-branch "spec" :repo-path "."
                                           :workspace/merge-parents [{:branch "task/env-a"}]}))))
  (testing "given merge parents and no host base → neither the parent's :branch nor the merge parents"
    (is (= {:repo-path "."}
           (governed/host-worktree-config {:branch "task/env-a" :repo-path "."
                                           :workspace/merge-parents [{:branch "task/env-a"}]}))))
  (testing "given neither → the config unchanged"
    (is (= {:branch "main" :repo-path "."} (governed/host-worktree-config {:branch "main" :repo-path "."})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dag-contexts
  "{builder dag-context} as each run kind builds it, its registry holding
   `pushed`: a standard run's (`execution-dag/dag-context`) and a
   configurable run's (`execute-dag-for-plan`)."
  []
  (let [seen (atom nil)]
    (with-redefs [dag-orch/execute-plan-as-dag (fn [_ dag-context] (reset! seen dag-context) {:success? true})]
      (configurable-dag/execute-dag-for-plan (context/create-context workflow {:task "Test"} run-opts)
                                             {:plan/tasks []} run-opts {}))
    (update-vals {:execution-dag    (#'execution-dag/dag-context (context/create-context workflow {:task "Test"} run-opts))
                  :configurable-dag @seen}
                 #(assoc % :dag/branch-registry
                         (atom (reduce-kv dag/register-branch (dag/create-branch-registry) pushed))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-task-s-host-worktree-is-cut-from-the-spec-branch
  (doseq [[builder dag-context] (dag-contexts)]
    (testing (str "given a governed task with one parent, built by " (name builder)
                  " → the host worktree from the spec branch; the capsule from the parent's branch")
      (let [{:keys [worktree capsule]} (acquired-configs dag-context {:task/id :d :task/description "d" :task/deps [:a]})]
        (is (= "spec" (:branch worktree)))
        (is (= "task/env-a" (:branch capsule)))
        (is (not-any? #(contains? % :host-base-branch) [worktree capsule]))))
    (testing (str "given a governed task with two parents, built by " (name builder)
                  " → the host worktree from the spec branch with no merge parents; the capsule with :a's branch and both parents")
      (let [{:keys [worktree capsule]} (acquired-configs dag-context {:task/id :c :task/description "c" :task/deps [:a :b]})]
        (is (= "spec" (:branch worktree)))
        (is (not (contains? worktree :workspace/merge-parents)))
        (is (= "task/env-a" (:branch capsule)))
        (is (= [(:a pushed) (:b pushed)]
               (:workspace/merge-parents capsule)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.governed-host-base-test))
