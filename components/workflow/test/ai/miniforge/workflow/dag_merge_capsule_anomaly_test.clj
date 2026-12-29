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
(ns ai.miniforge.workflow.dag-merge-capsule-anomaly-test
  "A governed task's capsule merge error becomes the DAG's multi-parent
   anomaly, through the acquisition failure `environment-records/build`
   throws for it."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.dag-merge-capsule-anomaly :as sut]
   [ai.miniforge.workflow.dag-task-execution :as execution]
   [ai.miniforge.workflow.environment-records :as records]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private conflict
  "A `merge-parents!` conflict, as the capsule's acquisition returns it."
  (dag/err :merge-conflict "The merge of the task's parents conflicted in: src/a.clj"
           {:merge/parents [{:branch "task/env-a"} {:branch "task/env-b"}]
            :merge/strategy "ort" :merge/conflicts ["src/a.clj"]
            :git/exit 1 :git/output "CONFLICT (content): src/a.clj"}))

(defn- ^{:stratum 0} build-thrown
  "The ex-data `environment-records/build` throws for a capsule whose
   acquisition returned RESULT."
  [result]
  (try
    (records/build ::capsule (random-uuid) :governed {}
                   {:acquire-env! (constantly result) :result-ok? dag/ok? :result-unwrap dag/unwrap})
    nil
    (catch Exception e (ex-data e))))

(deftest ^{:stratum 0} test-a-parent-named-like-a-rate-limit-fails-as-no-rate-limit
  (testing "given a governed task whose unpushed parent's id reads like a
            rate limit → the task fails with the not-pushed anomaly, as no
            rate limit, and its sub-workflow does not run"
    (let [context {:llm-backend {:fake true}
                   :execution/workflow {:workflow/pipeline []}
                   :execution/opts {:execution-mode :governed :branch "main"}
                   :dag/branch-registry (atom (dag/create-branch-registry))
                   :execution/run-pipeline-fn (fn [& _] (throw (ex-info "sub-workflow ran" {})))}
          result (execution/execute-single-task
                  {:task/id :c :task/description "c" :task/deps [:rate-limit-429 :b]} context)]
      (is (= :not-pushed (get-in result [:error :data :merge/anomaly :merge/reason])))
      (is (false? (get-in result [:error :data :rate-limited?]))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} category
  "The anomaly category the capsule error CODE maps to, or nil."
  [code]
  (:anomaly/category (sut/acquisition-anomaly :c (build-thrown (dag/err code "m" {})))))

(deftest ^{:stratum 1} test-a-capsule-conflict-fails-the-task-with-its-paths
  (testing "given a governed task whose capsule's merge conflicted → the task
            fails with the conflict anomaly, its message and paths, as no
            rate limit"
    (let [context {:llm-backend {:fake true}
                   :execution/workflow {:workflow/pipeline []}
                   :execution/opts {:branch "main"}
                   :execution/run-pipeline-fn (fn [_ _ _] (records/build ::capsule (random-uuid) :governed {}
                                                                         {:acquire-env! (constantly conflict)
                                                                          :result-ok? dag/ok?
                                                                          :result-unwrap dag/unwrap}))}
          result (execution/execute-single-task {:task/id :c :task/description "c" :task/deps []} context)
          anomaly (get-in result [:error :data :merge/anomaly])]
      (is (dag/err? result))
      (is (= :anomalies/dag-multi-parent-conflict (:anomaly/category anomaly)))
      (is (= ["src/a.clj"] (:merge/conflicts anomaly)))
      (is (= "The merge of the task's parents conflicted in: src/a.clj" (get-in result [:error :message])))
      (is (false? (get-in result [:error :data :rate-limited?]))))))

(deftest ^{:stratum 1} test-each-task-failure-is-caught-by-its-own-handler
  (doseq [[label thrown expected]
          [["a capsule merge conflict" #(records/build ::capsule (random-uuid) :governed {}
                                                       {:acquire-env! (constantly conflict) :result-ok? dag/ok?
                                                        :result-unwrap dag/unwrap})
            {:code :task-execution-failed :merge? true}]
           ["an acquisition failure with no merge error"
            #(response/throw-anomaly! :anomalies.executor/acquisition-failed "no capsule" {})
            {:code :task-execution-failed :merge? false :message #"^Task failed: throw\+: .*no capsule"}]
           ["an interrupt" #(throw (InterruptedException. "stop"))
            {:code :task-cancelled :merge? false :message #"^Task cancelled: stop$"}]
           ["an ex-info" #(throw (ex-info "boom" {:x 1}))
            {:code :task-execution-failed :merge? false :message #"^Task failed: boom$"}]
           ["an exception" #(throw (IllegalStateException. "bad"))
            {:code :task-execution-failed :merge? false :message #"^Task failed: bad$"}]]]
    (testing (str "given " label " in a task's run → " (:code expected))
      (let [result (execution/execute-single-task
                    {:task/id :c :task/description "c" :task/deps []}
                    {:llm-backend {:fake true}
                     :execution/workflow {:workflow/pipeline []}
                     :execution/opts {:branch "main"}
                     :execution/run-pipeline-fn (fn [& _] (thrown))})
            interrupted? (Thread/interrupted)]
        (is (= (:code expected) (get-in result [:error :code])) label)
        (is (= (:merge? expected) (contains? (get-in result [:error :data]) :merge/anomaly)) label)
        (when-let [message (:message expected)]
          (is (re-find message (get-in result [:error :message] "")) label))
        (is (= (= :task-cancelled (:code expected)) interrupted?) label)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-capsule-merge-error-maps-to-its-anomaly
  (testing "given each capsule merge error code → the multi-parent category
            the host merge gives for the same failure"
    (is (= {:merge-conflict             :anomalies/dag-multi-parent-conflict
            :merge-unrelated-histories  :anomalies/dag-multi-parent-unrelated-histories
            :merge-parent-unresolvable  :anomalies/dag-multi-parent-branch-unresolvable
            :merge-parent-stale         :anomalies/dag-multi-parent-branch-unresolvable
            :merge-parent-invalid       :anomalies/dag-multi-parent-branch-name-invalid
            :merge-parent-check-failed  :anomalies/dag-multi-parent-merge-failed
            :merge-failed               :anomalies/dag-multi-parent-merge-failed
            :merge-git-too-old          :anomalies/dag-multi-parent-merge-failed
            :merge-parents-without-repo :anomalies/dag-multi-parent-merge-failed
            :merge-parents-unsupported  :anomalies/dag-multi-parent-strategy-unsupported}
           (into {} (map (juxt identity category))
                 [:merge-conflict :merge-unrelated-histories :merge-parent-unresolvable
                  :merge-parent-stale :merge-parent-invalid :merge-parent-check-failed
                  :merge-failed :merge-git-too-old :merge-parents-without-repo
                  :merge-parents-unsupported]))))
  (testing "given a stale parent → :merge/reason :stale, telling it from one not found"
    (is (= :stale (:merge/reason (sut/acquisition-anomaly :c (build-thrown (dag/err :merge-parent-stale "m" {})))))))
  (testing "given another error code, or a failure that is no acquisition failure → nil"
    (is (nil? (category :capsule-default-branch-unresolved)))
    (is (nil? (sut/acquisition-anomaly :c {:anomaly/category :anomalies/fault
                                           :acquisition/error {:code :merge-conflict}})))))
