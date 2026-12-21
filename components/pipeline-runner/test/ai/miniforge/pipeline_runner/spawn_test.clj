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
(ns ai.miniforge.pipeline-runner.spawn-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-runner.interface :as runner]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} parent-id #uuid "6f1c1a52-3a43-4c39-9d5e-0b5f6f1e2a11")

(def ^{:stratum 0} issues
  [{:iid 1}
   {:iid 2}])

(defn- ^{:stratum 0} notes-per-issue
  "One notes child per issue record."
  [records _config]
  (map (fn [{:keys [iid]}] {:spawn/name   (str "Notes #" iid)
                            :spawn/family :ingest})
       records))

(defn- ^{:stratum 0} pass-through-child
  "A spawn request for a pass-through child named `child-name`, spawning
   with `spawn-key` when given."
  [child-name spawn-key]
  {:spawn/name   child-name
   :spawn/family :normalize
   :spawn/config (cond-> {:stage/pass-through? true}
                   spawn-key (assoc :stage/spawn-fn spawn-key))})

(def ^{:stratum 0} offset-cursor
  {:cursor/type  :offset
   :cursor/value 2})

(defn- ^{:stratum 0} issues-source
  "A source connector whose extract answers two issues and the offset
   cursor after them."
  []
  (reify
    conn/Connector
    (connect [_ _config _auth]
      {:connection/handle :issues-handle})
    (close [_ _handle]
      {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts]
      {:schemas []})
    (extract [_ _handle _schema-name _opts]
      {:records        [{:iid 1}
                        {:iid 2}]
       :extract/cursor {:cursor/type  :offset
                        :cursor/value 2}})
    (checkpoint [_ _handle _connector-id _cursor-state]
      {})))

(def ^{:stratum 0} ingest-pipeline
  "One ingest stage over the issues source whose spawn fn is :notes."
  {:pipeline/id              #uuid "5b6c7d8e-9f0a-4b1c-8d2e-3f4a5b6c7d8e"
   :pipeline/name            "Ingesting"
   :pipeline/version         "1.0.0"
   :pipeline/stages          [{:stage/id              #uuid "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d"
                               :stage/name            "Ingest issues"
                               :stage/family          :ingest
                               :stage/connector-ref   :issues
                               :stage/input-datasets  []
                               :stage/output-datasets [#uuid "9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b"]
                               :stage/dependencies    []
                               :stage/config          {:stage/spawn-fn :notes}}]
   :pipeline/mode            :full-refresh
   :pipeline/input-datasets  []
   :pipeline/output-datasets [#uuid "9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b"]})

(defn- ^{:stratum 0} parent-stage
  "A pass-through stage at `id`, from an issues dataset to a notes dataset,
   whose spawn fn is :notes."
  [id]
  {:stage/id              id
   :stage/name            "Issues"
   :stage/family          :normalize
   :stage/input-datasets  [#uuid "3d2b7c1e-5f4a-4b6e-9c8d-1a2b3c4d5e6f"]
   :stage/output-datasets [#uuid "7a8b9c0d-1e2f-4a3b-8c4d-5e6f7a8b9c0d"]
   :stage/dependencies    []
   :stage/config          {:stage/pass-through? true
                           :stage/spawn-fn      :notes}})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-parent
  "Execute the parent stage at `id` on the issues with `context`."
  [id context]
  (runner/execute-stage (parent-stage id) {} context {:datasets {}
                                                      :records  issues}))

(def ^{:stratum 1} spawning-pipeline
  "One parent stage. Its spawn fn ignores its records and spawns A and B;
   A spawns A1."
  (let [stage (parent-stage parent-id)]
    {:pipeline/id              #uuid "0e8f4a43-6c1d-4f43-8a7e-2c4b1d9e5f20"
     :pipeline/name            "Spawning"
     :pipeline/version         "1.0.0"
     :pipeline/stages          [stage]
     :pipeline/mode            :full-refresh
     :pipeline/input-datasets  (:stage/input-datasets stage)
     :pipeline/output-datasets (:stage/output-datasets stage)}))

(def ^{:stratum 1} spawning-context
  {:spawn-fns {:notes (fn [_records _config]
                        [(pass-through-child "A" :grandchild)
                         (pass-through-child "B" nil)])
               :grandchild (fn [_records _config]
                             [(pass-through-child "A1" nil)])}})

(deftest ^{:stratum 1} test-a-failed-spawn-leaves-the-ingest-cursor-where-it-was
  (let [stage      (first (:pipeline/stages ingest-pipeline))
        connectors {:issues (issues-source)}
        run        (fn [spawn-fn]
                     (let [context {:spawn-fns {:notes spawn-fn}}]
                       {:stage (runner/execute-stage stage connectors context {:datasets {}
                                                                               :records  []})
                        :run   (runner/execute-pipeline ingest-pipeline connectors context)}))]
    (testing "given an ingest stage whose spawn fn succeeds → its result carries the cursor and the run records it"
      (let [{:keys [stage run]} (run (fn [_ _] []))]
        (is (= offset-cursor (:cursor stage)))
        (is (= offset-cursor (get-in run [:pipeline-run :pipeline-run/connector-cursors (:stage/id stage) :cursor])))))
    (testing "given an ingest stage whose spawn fn throws → its result has no cursor and the run records none"
      (let [{:keys [stage run]} (run (fn [_ _] (throw (IllegalStateException. "spawn broke"))))]
        (is (= :failed (:status stage)))
        (is (not (contains? stage :cursor)))
        (is (not (:success? run)))
        (is (empty? (get-in run [:pipeline-run :pipeline-run/connector-cursors])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-spawned-children-are-result-data-with-stable-ids
  (testing "given a completed stage whose spawn fn names two children → its result lists them, ids derived from the parent's id and each name"
    (let [result   (run-parent parent-id {:spawn-fns {:notes notes-per-issue}})
          children (:stage/spawns result)]
      (is (= :succeeded (get-in result [:stage/outcome :stage.outcome/kind])))
      (is (= [(plan/child-stage-id parent-id "Notes #1")
              (plan/child-stage-id parent-id "Notes #2")]
             (map :stage/id children)))
      (is (= ["Notes #1" "Notes #2"] (map :stage/name children)))
      (is (every? #(= [parent-id] (:stage/dependencies %)) children))
      (is (every? #(= :ingest (:stage/family %)) children))))
  (testing "given the same stage run again on the same records → the same children, ids included"
    (is (= (:stage/spawns (run-parent parent-id {:spawn-fns {:notes notes-per-issue}}))
           (:stage/spawns (run-parent parent-id {:spawn-fns {:notes notes-per-issue}})))))
  (testing "given another parent id → other child ids"
    (let [other-id (plan/child-stage-id parent-id "other parent")]
      (is (not= (map :stage/id (:stage/spawns (run-parent parent-id {:spawn-fns {:notes notes-per-issue}})))
                (map :stage/id (:stage/spawns (run-parent other-id {:spawn-fns {:notes notes-per-issue}}))))))))

(deftest ^{:stratum 2} test-stages-without-a-spawn-decision-are-unchanged
  (testing "given a stage whose config names no spawn fn → no :stage/spawns"
    (let [stage  (update (parent-stage parent-id) :stage/config dissoc :stage/spawn-fn)
          result (runner/execute-stage stage {} {} {:datasets {}
                                                     :records  issues})]
      (is (= :completed (:status result)))
      (is (not (contains? result :stage/spawns)))))
  (testing "given a spawn fn that returns nil → the stage completes with no children"
    (let [result (run-parent parent-id {:spawn-fns {:notes (constantly nil)}})]
      (is (= :completed (:status result)))
      (is (= [] (:stage/spawns result)))))
  (testing "given a stage that does not complete → no :stage/spawns, and its spawn fn is not called"
    (let [called (atom false)
          result (run-parent parent-id {:cancelled? (constantly true)
                                        :spawn-fns  {:notes (fn [_ _] (reset! called true) [])}})]
      (is (= :cancelled (:status result)))
      (is (not (contains? result :stage/spawns)))
      (is (false? @called)))))

(deftest ^{:stratum 2} test-bad-spawn-decisions-fail-the-stage
  (doseq [[label spawn-fns error-kind outcome-kind]
          [["a spawn fn that throws"
            {:notes (fn [_ _] (throw (IllegalStateException. "spawn broke")))} nil :permanent-failure]
           ["a lazy seq that throws when read"
            {:notes (fn [records _] (map (fn [_] (throw (IllegalStateException. "late"))) records))}
            nil :permanent-failure]
           ["a thrown retryable anomaly"
            {:notes (fn [_ _] (throw (ex-info "source timed out" {:anomaly/category :anomalies/timeout})))}
            nil :transient-failure]
           ["a failed assert"
            {:notes (fn [_ _] (assert false "no notes"))} nil :permanent-failure]
           ["a lazy seq whose assert fails when read"
            {:notes (fn [records _] (map (fn [_] (assert false "late")) records))}
            nil :permanent-failure]
           ["a result that is not a collection"
            {:notes (fn [_ _] 42)} :execution :permanent-failure]
           ["an empty string"
            {:notes (fn [_ _] "")} :execution :permanent-failure]
           ["a map in place of a collection of requests"
            {:notes (fn [_ _] {:spawn/name "A"})} :execution :permanent-failure]
           ["a request holding a function"
            {:notes (fn [_ _] [{:spawn/name   "A"
                                :spawn/config {:check-fn string?}}])}
            :execution :permanent-failure]
           ["a request that is not a map"
            {:notes (fn [_ _] ["Notes #1"])} :execution :permanent-failure]
           ["a request without a name"
            {:notes (fn [_ _] [{:spawn/family :ingest}])} :execution :permanent-failure]
           ["a request with a blank name"
            {:notes (fn [_ _] [{:spawn/name " "}])} :execution :permanent-failure]
           ["two requests with one name"
            {:notes (fn [_ _] [{:spawn/name "A"} {:spawn/name "A"}])} :execution :permanent-failure]
           ["no spawn fn registered under the stage's key"
            {} :configuration :permanent-failure]]]
    (testing (str "given " label " → the stage fails with no children, records or cursor")
      (let [result (run-parent parent-id {:spawn-fns spawn-fns})]
        (is (= :failed (:status result)))
        (is (= error-kind (:error-kind result)))
        (is (= outcome-kind (get-in result [:stage/outcome :stage.outcome/kind])))
        (is (string? (:error-message result)))
        (is (not-any? #(contains? result %) [:stage/spawns :records :cursor]))))))

(deftest ^{:stratum 2} test-replaying-a-pipeline-spawns-the-same-child-graph
  (testing "given one pipeline run twice → the same stages run in the same order, children and grandchildren with derived ids"
    (let [stage-ids (fn []
                      (let [result (runner/execute-pipeline spawning-pipeline {} spawning-context)]
                        (is (:success? result))
                        (mapv :stage/id (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
          first-run (stage-ids)
          child-a   (plan/child-stage-id parent-id "A")]
      (is (= first-run (stage-ids)))
      (is (= #{parent-id
               child-a
               (plan/child-stage-id parent-id "B")
               (plan/child-stage-id child-a "A1")}
             (set first-run))))))

(deftest ^{:stratum 2} test-stage-runs-list-the-stages-they-waited-for
  (testing "given a stage declared after the parent only → its run lists the parent, both children and the grandchild; theirs list their parents"
    (let [join-id  #uuid "6f1e2d3c-4b5a-4978-8c6d-5e4f3a2b1c0d"
          join     (assoc (parent-stage join-id)
                          :stage/name         "Join"
                          :stage/dependencies [parent-id]
                          :stage/config       {:stage/pass-through? true})
          child    (partial plan/child-stage-id parent-id)
          a1       (plan/child-stage-id (child "A") "A1")
          result   (runner/execute-pipeline (update spawning-pipeline :pipeline/stages conj join) {} spawning-context)
          waited   (into {}
                         (map (juxt :stage/id (comp set :stage/dependencies)))
                         (get-in result [:pipeline-run :pipeline-run/stage-runs]))]
      (is (= {parent-id   #{}
              (child "A") #{parent-id}
              (child "B") #{parent-id}
              a1          #{(child "A")}
              join-id     #{parent-id (child "A") (child "B") a1}}
             waited)))))

(comment
  (run-parent parent-id {:spawn-fns {:notes notes-per-issue}}))
