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
(ns ai.miniforge.workflow.dag-resume-branches-test
  "A resumed DAG run restores the branch-registry entries of the tasks that
   finished in earlier attempts and seeds its registry with them, so a
   dependent forks from its parents. A parent with no entry fails the
   dependent."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.checkpoint-store :as checkpoint-store]
   [ai.miniforge.workflow.configurable-dag :as configurable-dag]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-rate-limit :as dag-rate-limit]
   [ai.miniforge.workflow.dag-sub-workflow :as sub]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.interface.resume :as workflow-resume]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} sha-a (apply str (repeat 40 "a")))

(def ^{:stratum 0 :private true} sha-b (apply str (repeat 40 "b")))

(defn- ^{:stratum 0} task [id deps]
  {:task/id id :task/description (name id) :task/deps deps})

(defn- ^{:stratum 0} task-opts-in
  "The sub-workflow opts of each task the DAG of TASKS runs in the DAG
   context CONTEXT, by id, each with the run's branch registry as the task
   saw it under ::registry. The host merge throws."
  [context tasks]
  (let [seen    (atom {})
        execute (fn [task-def ctx]
                  (swap! seen assoc (:task/id task-def)
                         (assoc (sub/task-sub-opts ctx task-def) ::registry @(:dag/branch-registry ctx)))
                  (dag/ok {:task-id (:task/id task-def) :status :implemented}))]
    (with-redefs [dag-merge/merge-parent-branches! (fn [& _] (throw (ex-info "host merge ran" {})))]
      (dag-loop/execute-dag-loop (into {} (map (juxt :task/id identity)) tasks)
                                 context (log/create-logger {:min-level :error}) execute))
    @seen))

(defn- ^{:stratum 0} built-dag-contexts
  "The DAG context each run kind's builder gives a resumed run with the
   flat options OPTS: a standard run's (`execution-dag/dag-context` over
   `create-context`) and a configurable run's (`execute-dag-for-plan`,
   which `run-configurable-workflow` passes OPTS)."
  [opts]
  (let [workflow {:workflow/id :resumed-dag :workflow/version "1.0.0" :workflow/pipeline [{:phase :plan}]}
        run      (context/create-context workflow {:task "Test"} opts)
        seen     (atom nil)]
    (with-redefs [dag-orch/execute-plan-as-dag (fn [_ dag-context] (reset! seen dag-context) {:success? true})]
      (configurable-dag/execute-dag-for-plan run {:plan/tasks []} opts {}))
    {:standard     (#'execution-dag/dag-context run)
     :configurable @seen}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resumed-opts
  "`task-opts-in` for a run in MODE whose earlier attempt finished the ids
   EARLIER with entries BRANCHES."
  [mode tasks earlier branches]
  (task-opts-in {:execution/opts {:execution-mode mode :branch "main" :repo-path "."}
                 :pre-completed-ids earlier
                 :pre-completed-branches branches}
                tasks))

(def ^{:stratum 1 :private true} recorded
  "The entries of tasks :a and :b, which finished in an earlier attempt."
  {:a {:branch "task/env-a" :pr-branch nil :commit-sha sha-a}
   :b {:branch "task/env-b" :pr-branch nil :commit-sha sha-b}})

(deftest ^{:stratum 1} test-a-pause-records-the-completed-tasks-branches
  (testing "given a rate-limit pause after :z finished in an earlier batch,
            :a and :n (no branch) in this one, and :p (recorded with no
            branch) and :u (no record) in an earlier attempt → :z's and :a's
            entries, {} for :n and :p, nothing for :u or the rate-limited :b"
    (let [registry (atom (dag/register-branch (dag/create-branch-registry) :z {:branch "task/env-z"}))
          batch    {:a (dag/ok {:task-branch "task/env-a" :task-commit-sha sha-a})
                    :n (dag/ok {:status :implemented})
                    :b (dag/err :rate-limited "429 too many requests")}
          decision (dag-rate-limit/handle-rate-limit-in-batch
                    {:execution/opts {:self-healing {:backend-auto-switch false}}
                     :dag/branch-registry registry
                     :pre-completed-ids #{:p :u}
                     :pre-completed-branches {:p {}}}
                    #{:b} #{:z :a :n :p :u} #{} {} batch nil nil nil)]
      (is (= :pause (:action decision)))
      (is (= {:z {:branch "task/env-z"}
              :a {:branch "task/env-a" :pr-branch nil :commit-sha sha-a}
              :n {}
              :p {}}
             (get-in decision [:result :branches]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-resumed-chain-child-forks-from-its-parent
  (testing "given a resumed local run whose task :a finished earlier → its
            child :b forks from :a's branch"
    (is (= "task/env-a"
           (get-in (resumed-opts :local [(task :a []) (task :b [:a])] #{:a} (select-keys recorded [:a]))
                   [:b :branch])))))

(deftest ^{:stratum 2} test-a-resumed-governed-fan-in-gets-every-parent
  (testing "given a resumed governed run whose :a and :b finished earlier →
            :c's capsule gets both parents with their commits"
    (is (= [{:branch "task/env-a" :commit-sha sha-a} {:branch "task/env-b" :commit-sha sha-b}]
           (get-in (resumed-opts :governed [(task :a []) (task :b []) (task :c [:a :b])] #{:a :b} recorded)
                   [:c :workspace/merge-parents])))))

(deftest ^{:stratum 2} test-a-parent-with-no-recorded-branch-fails-its-child
  (testing "given a parent that finished earlier with no entry, as in a
            checkpoint that kept none → the child fails with the
            not-recorded anomaly, for one parent or two, in either mode"
    (doseq [mode [:local :governed]
            deps [[:a] [:a :b]]]
      (let [opts    (get (resumed-opts mode [(task :a []) (task :b []) (task :c deps)] #{:a :b}
                                       (select-keys recorded [:b]))
                         :c)
            anomaly (:dag/merge-anomaly opts)]
        (is (= :not-recorded (:merge/reason anomaly)) (pr-str mode deps))
        (is (= {:task/id :a} (:merge/parent anomaly)) (pr-str mode deps))
        (is (str/includes? (str (:anomaly/message anomaly)) "Rerun the workflow from the start") (pr-str mode deps))
        (is (not (contains? opts :branch)) (pr-str mode deps)))))
  (testing "given a parent that finished in this attempt with no branch →
            the child is not failed for it"
    (is (not (contains? (:b (resumed-opts :local [(task :a []) (task :b [:a])] #{} {}))
                        :dag/merge-anomaly)))))

(deftest ^{:stratum 2} test-a-parent-recorded-with-no-branch-is-handled-as-in-a-fresh-run
  (testing "given a parent that finished earlier and was recorded with no
            branch → the child gets the base a fresh run gives it, for one
            parent in either mode and two in a governed run (a local run's
            two go to the host merge), no not-recorded anomaly, and no
            registry entry for it, which the combined output would count
            as a branch"
    (doseq [[mode deps] [[:local [:a]] [:governed [:a]] [:governed [:a :b]]]]
      (let [tasks   [(task :a []) (task :b []) (task :c deps)]
            base    #(select-keys (:c %) [:branch :workspace/merge-parents :dag/merge-anomaly])
            resumed (resumed-opts mode tasks #{:a :b} (assoc (select-keys recorded [:b]) :a {}))
            fresh   (resumed-opts mode tasks #{:b} (select-keys recorded [:b]))]
        (is (not= :not-recorded (get-in resumed [:c :dag/merge-anomaly :merge/reason])) (pr-str mode deps))
        (is (= (base fresh) (base resumed)) (pr-str mode deps))
        (is (nil? (dag/lookup-branch (get-in resumed [:c ::registry]) :a)) (pr-str mode deps))))))

(deftest ^{:stratum 2} test-a-checkpoint-resume-restores-the-branches
  (testing "given a checkpoint of a paused DAG with entries → the workflow's
            resume context holds them; given no checkpoint → an empty map"
    (with-redefs [checkpoint-store/load-checkpoint-data
                  (fn [_ _] {:machine-snapshot {:execution/dag-result {:completed-task-ids [:a :b]
                                                                       :branches recorded}}})]
      (is (= recorded (:pre-completed-branches (workflow-resume/resume-context (str (random-uuid)))))))
    (with-redefs [checkpoint-store/load-checkpoint-data (fn [_ _] nil)]
      (is (= {} (:pre-completed-branches (workflow-resume/resume-context (str (random-uuid)))))))))

(deftest ^{:stratum 2} test-a-resume-s-records-reach-its-tasks-through-each-run-kind-s-builder
  (doseq [[kind dag-context] (built-dag-contexts {:execution-mode :governed :branch "main" :repo-path "."
                                                  :pre-completed-dag-tasks #{:a :b}
                                                  :pre-completed-dag-branches (select-keys recorded [:b])})]
    (testing (str "given a resumed governed " (name kind) " run's flat options whose :a and :b
                  finished earlier, :b recorded → :d's capsule gets :b's branch and commit, and
                  :c fails as not recorded for :a")
      (let [opts (task-opts-in dag-context [(task :a []) (task :b []) (task :c [:a]) (task :d [:b])])]
        (is (= "task/env-b" (get-in opts [:d :branch])) (name kind))
        (is (= :not-recorded (get-in opts [:c :dag/merge-anomaly :merge/reason])) (name kind))))))

(deftest ^{:stratum 2} test-a-rewound-resume-uses-no-record-of-a-task-it-runs-again
  (doseq [[mode deps] [[:local [:a]] [:governed [:a :b]]]
          :let [opts  {:execution-mode mode :branch "main" :repo-path "."}
                fresh (built-dag-contexts opts)]
          [kind dag-context] (built-dag-contexts (assoc opts :pre-completed-dag-tasks #{}
                                                        :pre-completed-dag-branches recorded))]
    (testing (str "given a " (name mode) " " (name kind) " resume rewound to the plan, so no task
                  stays completed, with the earlier attempt's records → :a and :b run again and
                  finish with no branch, and :c gets the base a fresh run gives it")
      (let [tasks   [(task :a []) (task :b []) (task :c deps)]
            base    #(select-keys (:c %) [:branch :workspace/merge-parents :dag/merge-anomaly])
            resumed (task-opts-in dag-context tasks)]
        (is (= (base (task-opts-in (get fresh kind) tasks)) (base resumed)) (name kind))
        (is (nil? (dag/lookup-branch (get-in resumed [:c ::registry]) :a)) (name kind))))))

(deftest ^{:stratum 2} test-every-dag-context-carries-the-restored-branches
  (testing "given a resumed run's opts with entries → the run's DAG context
            and a configurable workflow's both hold them"
    (let [ctx {:execution/id (random-uuid)
               :execution/opts {:pre-completed-dag-tasks #{:a} :pre-completed-dag-branches recorded}}]
      (is (= recorded (:pre-completed-branches (#'execution-dag/dag-context ctx))))
      (is (= recorded (:pre-completed-branches (#'configurable-dag/build-dag-context ctx {} {})))))))
