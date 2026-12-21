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
(ns ai.miniforge.workflow.dag-combined-output-test
  "Which tasks are a DAG's leaves, and what landing passes through when it
   has nothing it can land."
  (:require
   [ai.miniforge.workflow.dag-combined-output :as combined]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tasks
  "Three tasks: :b builds on :a, :c stands alone. :b and :c are the leaves."
  {:a {:task/id :a}
   :b {:task/id :b :task/deps #{:a}}
   :c {:task/id :c}})

(deftest ^{:stratum 0} land-combined-passes-through-what-it-cannot-land-test
  (let [merge-failure {:anomaly/category :anomalies/dag-multi-parent-conflict
                       :anomaly/message  "conflict"}
        unavailable   {:combined/status :unavailable :combined/missing [:b]}]
    (is (nil? (combined/land-combined! "/unused" nil)))
    (is (= merge-failure (combined/land-combined! "/unused" merge-failure)))
    (is (= unavailable (combined/land-combined! "/unused" unavailable)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} leaf-task-ids-test
  (testing "completed tasks no other task depends on, in a stable order"
    (is (= [:b :c] (combined/leaf-task-ids tasks #{:c :a :b}))))
  (testing "an id the plan does not have is left out"
    (is (= [:b :c] (combined/leaf-task-ids tasks #{:a :b :c :gone})))))

(deftest ^{:stratum 1} with-combined-output-test
  (testing "a failed DAG gets no combined output"
    (is (= {:success? false} (combined/with-combined-output {:success? false} {} tasks #{:a :b :c}))))
  (testing "a DAG with no completed task gets none"
    (is (= {:success? true} (combined/with-combined-output {:success? true} {} tasks #{})))))
