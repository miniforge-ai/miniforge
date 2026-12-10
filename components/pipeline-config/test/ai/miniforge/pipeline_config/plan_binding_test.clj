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
(ns ai.miniforge.pipeline-config.plan-binding-test
  "An admitted plan binds to this worker's refs, rules and environment with
   the plan's own ids, and refuses an environment or inputs other than the
   admitted ones."
  (:require
   [ai.miniforge.data-quality.interface :as dq]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline.interface :as pipeline]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} request
  "An ingest and a quality check, with symbolic connector and dataset refs.
   The environment is as written: its placeholder is not interpolated."
  {:request/key         "nightly/2026-12-10"
   :request/pipeline    {:pipeline/name    "Bound"
                         :pipeline/version "1.0.0"
                         :pipeline/mode    :full-refresh
                         :pipeline/input-datasets  []
                         :pipeline/output-datasets [:ds/clean]
                         :pipeline/stages  [{:stage/name            "Ingest"
                                             :stage/family          :ingest
                                             :stage/connector-ref   :conn/in
                                             :stage/input-datasets  []
                                             :stage/output-datasets [:ds/raw]}
                                            {:stage/name            "Check"
                                             :stage/family          :validate
                                             :stage/dependencies    ["Ingest"]
                                             :stage/input-datasets  [:ds/raw]
                                             :stage/output-datasets [:ds/clean]
                                             :stage/config          {:stage/quality-pack {:pack/id    :checks
                                                                                          :pack/rules [{:rule/type :custom
                                                                                                        :rule/id   :non-empty}]}}}]}
   :request/environment {:env/stages {"Ingest" {:path "${PLAN_BINDING_TEST_UNSET}/in.csv"}}}
   :request/inputs      {:as-of "2026-12-10"}})

(def ^{:stratum 0} connector-id (random-uuid))

(def ^{:stratum 0} raw-id (random-uuid))

(def ^{:stratum 0} clean-id (random-uuid))

(defn- ^{:stratum 0} non-empty-check [record]
  {:valid?  (boolean (seq record))
   :message "record is empty"})

(defn- ^{:stratum 0} stage-named [pipeline-def stage-name]
  (some #(when (= stage-name (:stage/name %)) %) (:pipeline/stages pipeline-def)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} context
  (pc/create-resolution-context
   {:connector-refs {:conn/in connector-id}
    :dataset-refs   {:ds/raw   raw-id
                     :ds/clean clean-id}
    :rule-registry  {:non-empty (dq/custom-rule :non-empty non-empty-check)}}))

(def ^{:stratum 1} admitted (plan/admit request nil))

(def ^{:stratum 1} supplied
  {:environment (:request/environment request)
   :inputs      (:request/inputs request)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-binding-keeps-the-plans-ids
  (testing "given an admitted plan → a valid pipeline with the plan's run id, stage ids and dependencies, the same on every bind"
    (let [bound    (:pipeline (pc/bind-plan admitted supplied context))
          again    (:pipeline (pc/bind-plan admitted supplied context))
          plan-ids (mapv (juxt :stage/id :stage/dependencies) (:plan/stages admitted))]
      (is (:success? (pipeline/validate-pipeline bound)))
      (is (= (:plan/run-id admitted) (:pipeline/id bound)))
      (is (= plan-ids (mapv (juxt :stage/id :stage/dependencies) (:pipeline/stages bound))))
      (is (= bound again)))))

(deftest ^{:stratum 2} test-binding-resolves-the-workers-refs
  (testing "given this worker's refs, rules and environment → each stage resolved against them"
    (let [bound  (:pipeline (pc/bind-plan admitted supplied context))
          ingest (stage-named bound "Ingest")
          check  (stage-named bound "Check")
          [rule] (get-in check [:stage/config :stage/quality-pack :pack/rules])]
      (is (= connector-id (:stage/connector-ref ingest)))
      (is (= [raw-id] (:stage/output-datasets ingest)))
      (is (= [[raw-id] [clean-id]] ((juxt :stage/input-datasets :stage/output-datasets) check)))
      (is (= (get-in supplied [:environment :env/stages "Ingest"]) (:stage/config ingest)))
      (is (fn? (:rule/check-fn rule))))))

(deftest ^{:stratum 2} test-other-environment-or-inputs-are-refused
  (testing "given an environment or inputs other than the admitted ones → a failure naming which"
    (doseq [[field other]
            [[:environment (assoc-in supplied [:environment :env/stages "Ingest" :path] "/data/in.csv")]
             [:environment (dissoc supplied :environment)]
             [:inputs (assoc-in supplied [:inputs :as-of] "2026-12-11")]
             [:inputs (dissoc supplied :inputs)]]]
      (let [result (pc/bind-plan admitted other context)]
        (is (false? (:success? result)) (pr-str other))
        (is (= field (:bind/mismatch result)) (pr-str other))
        (is (= :invalid-input (get-in result [:anomaly :anomaly/type])) (pr-str other))))))
