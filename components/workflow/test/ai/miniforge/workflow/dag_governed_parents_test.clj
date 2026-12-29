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
(ns ai.miniforge.workflow.dag-governed-parents-test
  "A governed multi-parent task's parents go to its capsule, which merges
   them when it is acquired (`task-sub-opts`): the host merge never runs.
   A local run's task still merges on the host."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.workflow.configurable-dag :as configurable-dag]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-sub-workflow :as sut]
   [ai.miniforge.workflow.governed-environment :as governed]
   [ai.miniforge.workflow.runner-environment :as env]
   [ai.miniforge.workflow.runner-preparation :as prep]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private sha-a (apply str (repeat 40 "a")))

(def ^{:stratum 0} ^:private sha-b (apply str (repeat 40 "b")))

(def ^{:stratum 0} ^:private task-c
  {:task/id :c :task/description "c" :task/deps [:a :b]})

(def ^{:stratum 0} ^:private governed-run-opts
  "A governed run's options."
  {:execution-mode :governed :branch "main" :repo-path "."
   :executor-config {:docker {:image "docker.io/example/task:latest"}}})

(def ^{:stratum 0} ^:private workflow
  {:workflow/id :governed-dag :workflow/version "1.0.0" :workflow/pipeline [{:phase :plan}]})

(defn- ^{:stratum 0} with-registry
  "CONTEXT with a branch registry holding ENTRIES, as `execute-dag-loop`
   installs it."
  [context entries]
  (assoc context :dag/branch-registry
         (atom (reduce-kv dag/register-branch (dag/create-branch-registry) entries))))

(defn- ^{:stratum 0} run-context
  "The DAG context of a standard run with OPTS (`execution-dag/dag-context`
   over the run context `create-context` builds) whose branch registry
   holds ENTRIES."
  [opts entries]
  (assoc (#'execution-dag/dag-context
          (context/create-context {:workflow/id :governed-dag :workflow/version "1.0.0"
                                   :workflow/pipeline [{:phase :plan}]}
                                  {:task "Test"} opts))
         :dag/branch-registry (atom (reduce-kv dag/register-branch (dag/create-branch-registry) entries))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} configurable-dag-context
  "The DAG context a configurable run with INPUT, {:task \"Test\"} unless
   given, and the flat options OPTS gives its DAG: `run-configurable-workflow`
   passes OPTS to `create-context` and to `execute-dag-for-plan`, which
   builds it."
  ([opts] (configurable-dag-context opts {:task "Test"}))
  ([opts input]
   (let [seen (atom nil)]
     (with-redefs [dag-orch/execute-plan-as-dag (fn [_ dag-context] (reset! seen dag-context) {:success? true})]
       (configurable-dag/execute-dag-for-plan (context/create-context workflow input opts)
                                              {:plan/tasks []} opts {}))
     @seen)))

(def ^{:stratum 1} ^:private pushed
  "The registry entries of parents :a and :b, each at the commit it pushed."
  {:a {:branch "task/env-a" :commit-sha sha-a}
   :b {:branch "task/env-b" :commit-sha sha-b}})

(defn- ^{:stratum 1} governed-opts
  "task-c's opts in a governed run whose registry holds ENTRIES. The host
   merge throws, so a call to it fails the row."
  [entries]
  (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
    (sut/task-sub-opts (run-context governed-run-opts entries) task-c)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-task-passes-its-parents-to-its-capsule
  (testing "given a governed run whose parents :a and :b pushed → :branch is
            :a's, and the capsule gets both parents with their commits in
            dep order, with no host merge"
    (let [opts (governed-opts pushed)]
      (is (= "task/env-a" (:branch opts)))
      (is (= [{:branch "task/env-a" :commit-sha sha-a} {:branch "task/env-b" :commit-sha sha-b}]
             (:workspace/merge-parents opts)))
      (is (not (contains? opts :dag/merge-anomaly))))))

(deftest ^{:stratum 2} test-a-governed-task-with-an-unpushed-parent-fails-before-acquiring
  (testing "given a parent the registry lacks, or one with no pushed commit →
            the not-pushed anomaly naming that parent, and no :branch"
    (doseq [entries [(dissoc pushed :b) (update pushed :b dissoc :commit-sha)]]
      (let [opts (governed-opts entries)
            anomaly (:dag/merge-anomaly opts)]
        (is (= :anomalies/dag-multi-parent-branch-unresolvable (:anomaly/category anomaly)))
        (is (= {:task/id :b} (:merge/parent anomaly)))
        (is (= :not-pushed (:merge/reason anomaly)))
        (is (str/includes? (:anomaly/message anomaly) (str :b)))
        (is (not-any? #(contains? opts %) [:branch :workspace/merge-parents]))))))

(deftest ^{:stratum 2} test-a-governed-task-of-a-stopped-run-acquires-nothing
  (testing "given a stopped run → the merge-stopped anomaly, and no :branch or merge parents"
    (let [opts (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
                 (sut/task-sub-opts (assoc (run-context governed-run-opts pushed)
                                           :control-state (doto (es/create-control-state) es/cancel!))
                                    task-c))]
      (is (= :anomalies/dag-merge-stopped (get-in opts [:dag/merge-anomaly :anomaly/category])))
      (is (not-any? #(contains? opts %) [:branch :workspace/merge-parents])))))

(deftest ^{:stratum 2} test-a-governed-task-asking-for-another-strategy-is-refused
  (doseq [strategy [:sequential-merge :pile-on-merge]]
    (testing (str "given a governed task asking for " strategy " → strategy-unsupported, naming the capsule's one")
      (let [opts (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
                   (sut/task-sub-opts (run-context governed-run-opts pushed) (assoc task-c :task/merge-strategy strategy)))
            anomaly (:dag/merge-anomaly opts)]
        (is (= :anomalies/dag-multi-parent-strategy-unsupported (:anomaly/category anomaly)))
        (is (= strategy (:merge/strategy anomaly)))
        (is (= #{:git-merge} (:merge/supported anomaly)))
        (is (not (contains? opts :workspace/merge-parents)))))))

(deftest ^{:stratum 2} test-parents-at-one-commit-collapse-to-one
  (testing "given both parents at the same commit → :branch is the first, and
            no merge is passed"
    (let [opts (governed-opts (assoc-in pushed [:b :commit-sha] sha-a))]
      (is (= "task/env-a" (:branch opts)))
      (is (not (contains? opts :workspace/merge-parents))))))

(deftest ^{:stratum 2} test-a-local-task-still-merges-on-the-host
  (testing "given a local run → the host merge runs, its ref is :branch, and
            no merge parents are passed"
    (let [calls (atom 0)
          opts (with-redefs [dag-merge/merge-parent-branches!
                             (fn [_ _] (swap! calls inc) (dag/ok {:branch "refs/miniforge/dag-base/merged"}))]
                 (sut/task-sub-opts (run-context (assoc governed-run-opts :execution-mode :local) pushed) task-c))]
      (is (= 1 @calls))
      (is (= "refs/miniforge/dag-base/merged" (:branch opts)))
      (is (not (contains? opts :workspace/merge-parents))))))

(deftest ^{:stratum 2} test-every-dag-context-of-a-governed-run-takes-the-capsule-merge
  (testing "given a governed run's DAG context as each run kind builds it:
            a standard run's (`execution-dag/dag-context`) or a configurable
            run's, from its flat options (`execute-dag-for-plan`) → its task
            acquires a governed environment and its capsule gets the parents"
    (let [contexts {:execution-dag    (#'execution-dag/dag-context
                                       (context/create-context workflow {:task "Test"} governed-run-opts))
                    :configurable-dag (configurable-dag-context governed-run-opts)}]
      (doseq [[builder dag-context] contexts]
        (let [opts (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
                     (sut/task-sub-opts (with-registry dag-context pushed) task-c))]
          (is (= :governed (:execution-mode opts)) (name builder))
          (is (= 2 (count (:workspace/merge-parents opts))) (name builder)))))))

(deftest ^{:stratum 2} test-a-repository-given-only-in-the-input-reaches-each-task
  (testing "given a governed run whose repository URL is only in its input,
            built by each run kind's real builder → its task's run gets
            that URL"
    (let [input    {:task "Test" :repo-url "https://example.invalid/repo.git"}
          contexts {:execution-dag    (#'execution-dag/dag-context
                                       (context/create-context workflow input governed-run-opts))
                    :configurable-dag (configurable-dag-context governed-run-opts input)}]
      (doseq [[builder dag-context] contexts]
        (let [opts (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
                     (sut/task-sub-opts (with-registry dag-context pushed) task-c))]
          (is (= "https://example.invalid/repo.git" (:repo-url opts)) (name builder)))))))

(deftest ^{:stratum 2} test-the-capsule-s-config-carries-the-parents
  (testing "given a governed task with two pushed parents → the config its
            capsule is acquired with holds :a's branch and both parents"
    (let [seen (atom nil)
          fns {:create-registry (constantly ::registry)
               :select-exec     (constantly ::capsule)
               :executor-type   (constantly :docker)}]
      (with-redefs [config/user-config-requires-governed? (constantly false)
                    env/dag-executor-fns                  (constantly fns)
                    governed/acquire!                     (fn [_ _ _ env-config _] (reset! seen env-config) nil)]
        (prep/acquire-environment {:workflow/id :task-c} {} (governed-opts pushed)))
      (is (= "task/env-a" (:branch @seen)))
      (is (= [{:branch "task/env-a" :commit-sha sha-a} {:branch "task/env-b" :commit-sha sha-b}]
             (:workspace/merge-parents @seen))))))
