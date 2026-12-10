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
(ns ai.miniforge.workflow.dag-plan-component-deps-test
  "Tests for `dag-plan-component-deps`."
  (:require
   [ai.miniforge.workflow.dag-plan-component-deps :as sut]
   [clojure.test :refer [deftest testing is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dag-task
  "A task as `dag-plan/plan->dag-tasks` hands it to `add-creator-deps`:
   deps a set; EXTRA carries keys the plan may add, such as
   `:task/stratum`."
  [id deps description exclusive-files & {:as extra}]
  (merge {:task/id id
          :task/deps deps
          :task/description description
          :task/exclusive-files exclusive-files}
         extra))

(defn- ^{:stratum 0} deps-of
  "Map of task id to deps in TASKS."
  [tasks]
  (into {} (map (juxt :task/id :task/deps)) tasks))

(deftest ^{:stratum 0} test-reaches-follows-deps
  (testing "given a chain a → b → c, a reaches c and c does not reach a"
    (let [deps-map {:a #{:b} :b #{:c} :c #{}}]
      (is (true? (sut/reaches? deps-map :a :c)))
      (is (false? (sut/reaches? deps-map :c :a))))))

(deftest ^{:stratum 0} test-first-writers-drops-later-writers
  (testing "given c after a, and b unordered with both → a and b"
    (is (= #{:a :b} (sut/first-writers {:a #{} :b #{} :c #{:a}} #{:a :b :c})))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} rn-16-tasks
  "The task shape of a dogfood plan that left out canary's dependency on
   index-quality: both new, both stratum 0, no edge between them."
  [(dag-task :index-quality #{} "Create the index-quality component."
             ["components/index-quality/deps.edn"
              "components/index-quality/src/ai/miniforge/index_quality/interface.clj"]
             :task/stratum 0)
   (dag-task :canary #{}
             "deps on anomaly, repo-index, index-quality, logging.
              Depends on repo-index.interface and index-quality.interface."
             ["components/canary/deps.edn"
              "components/canary/src/ai/miniforge/canary/core.clj"]
             :task/stratum 0)
   (dag-task :events #{:canary} "The event-stream already has repo-index-quality-measured."
             ["components/event-stream/src/ai/miniforge/event_stream/core.clj"
              "components/event-stream/test/ai/miniforge/event_stream/canary_events_test.clj"]
             :task/stratum 1)
   (dag-task :integration #{:events}
             "Measure quality via index-quality/measure-quality, then run the canary."
             ["components/canary/test/ai/miniforge/canary/integration_test.clj"]
             :task/stratum 2)])

(def ^{:stratum 1} mutual-tasks
  "Two tasks, each creating a brick the other names."
  [(dag-task :a #{} "Uses beta." ["components/alpha/deps.edn"])
   (dag-task :b #{} "Uses alpha." ["components/beta/deps.edn"])])

(def ^{:stratum 1} create-use-update-tasks
  "A creates widget; B uses it with no edge; C, after both, edits
   widget's deps.edn."
  [(dag-task :a #{} "Create widget." ["components/widget/deps.edn"])
   (dag-task :b #{} "Calls widget.interface/render." ["components/panel/src/ai/miniforge/panel/core.clj"])
   (dag-task :c #{:a :b} "Add a dependency to widget." ["components/widget/deps.edn"])])

(deftest ^{:stratum 1} test-add-creator-deps-appends-to-ordered-deps
  (testing "given a task whose deps are a vector → the creator edge follows them, which keep their order"
    (let [tasks [(dag-task :widget [] "Create widget." ["components/widget/deps.edn"])
                 (dag-task :zeta [] "Zeta." ["components/zeta/src/ai/miniforge/zeta/core.clj"])
                 (dag-task :alpha [] "Alpha." ["components/alpha/src/ai/miniforge/alpha/core.clj"])
                 (dag-task :panel [:zeta :alpha] "Calls widget.interface/render."
                           ["components/panel/src/ai/miniforge/panel/core.clj"])]
          {wired :tasks} (sut/add-creator-deps tasks (constantly false))]
      (is (= [:zeta :alpha :widget] (:task/deps (last wired)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-add-creator-deps-adds-the-missing-edge
  (testing "given canary naming new index-quality with no edge → canary depends on it; others reach it"
    (let [{:keys [tasks added skipped]} (sut/add-creator-deps rn-16-tasks (constantly false))]
      (is (= {:index-quality #{} :canary #{:index-quality} :events #{:canary} :integration #{:events}}
             (deps-of tasks)))
      (is (= [{:task/id :canary :creator :index-quality :brick "components/index-quality"}] added))
      (is (empty? skipped)))))

(deftest ^{:stratum 2} test-add-creator-deps-uses-the-first-writer
  (testing "given a later task that edits a new brick's deps.edn → the user depends on the task that created it"
    (let [{:keys [tasks added skipped]} (sut/add-creator-deps create-use-update-tasks (constantly false))]
      (is (= {:a #{} :b #{:a} :c #{:a :b}} (deps-of tasks)))
      (is (= [{:task/id :b :creator :a :brick "components/widget"}] added))
      (is (empty? skipped)))))

(deftest ^{:stratum 2} test-add-creator-deps-leaves-existing-bricks
  (testing "given the bricks already exist → no edge added"
    (let [{:keys [tasks added]} (sut/add-creator-deps rn-16-tasks (constantly true))]
      (is (= (deps-of rn-16-tasks) (deps-of tasks)))
      (is (empty? added)))))

(deftest ^{:stratum 2} test-add-creator-deps-skips-a-cycle
  (testing "given two new bricks that name each other → the first edge added, the reverse skipped"
    (let [{:keys [tasks added skipped]} (sut/add-creator-deps mutual-tasks (constantly false))]
      (is (= {:a #{:b} :b #{}} (deps-of tasks)))
      (is (= [{:task/id :a :creator :b :brick "components/beta"}] added))
      (is (= [{:task/id :b :creator :a :brick "components/alpha"}] skipped)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-plan-component-deps-test)

  :leave-this-here)
