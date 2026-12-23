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
   [ai.miniforge.schema.interface :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ingest-name "Ingest")

(def ^{:stratum 0} check-name "Check")

(def ^{:stratum 0} host-variable
  "An environment variable every test host sets, so binding has a
   placeholder it can resolve."
  "PATH")

(def ^{:stratum 0} connector-id (random-uuid))

(def ^{:stratum 0} raw-id (random-uuid))

(def ^{:stratum 0} clean-id (random-uuid))

(defn- ^{:stratum 0} placeholder [variable]
  (str "${" variable "}"))

(defn- ^{:stratum 0} stage
  "A stage as a request declares it: symbolic dataset refs, no id."
  [stage-name family inputs outputs & {:as extra}]
  (merge {:stage/name            stage-name
          :stage/family          family
          :stage/input-datasets  inputs
          :stage/output-datasets outputs}
         extra))

(defn- ^{:stratum 0} supplied-from
  "The environment and inputs a worker is handed for `request`."
  [request]
  {:environment (:request/environment request)
   :inputs      (:request/inputs request)})

(defn- ^{:stratum 0} non-empty-check [record]
  {:valid?  (boolean (seq record))
   :message "record is empty"})

(defn- ^{:stratum 0} stage-without-check-fns [stage]
  (let [rules-path [:stage/config :stage/quality-pack :pack/rules]]
    (cond-> stage
      (get-in stage rules-path) (update-in rules-path (partial mapv #(dissoc % :rule/check-fn))))))

(defn- ^{:stratum 0} stage-named [pipeline-def stage-name]
  (some #(when (= stage-name (:stage/name %)) %) (:pipeline/stages pipeline-def)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} without-check-fns
  "`pipeline-def` with every quality rule's :rule/check-fn removed."
  [pipeline-def]
  (update pipeline-def :pipeline/stages (partial mapv stage-without-check-fns)))

(def ^{:stratum 1} request
  "An ingest and a quality check with symbolic connector and dataset refs.
   The environment is as written: its placeholder is unresolved."
  (let [search-path {:search-path (placeholder host-variable)}
        pack        {:pack/id    :checks
                     :pack/rules [{:rule/type :custom
                                   :rule/id   :non-empty}]}
        ingest      (stage ingest-name :ingest [] [:ds/raw] :stage/connector-ref :conn/in)
        check       (stage check-name :validate [:ds/raw] [:ds/clean]
                           :stage/dependencies [ingest-name]
                           :stage/config {:stage/quality-pack pack})]
    {:request/key         "nightly/2026-12-10"
     :request/pipeline    {:pipeline/name            "Bound"
                           :pipeline/version         "1.0.0"
                           :pipeline/mode            :full-refresh
                           :pipeline/input-datasets  []
                           :pipeline/output-datasets [:ds/clean]
                           :pipeline/stages          [ingest check]}
     :request/environment {:env/stages {ingest-name search-path}}
     :request/inputs      {:as-of "2026-12-10"}}))

(def ^{:stratum 1} context
  (let [rule (dq/custom-rule :non-empty non-empty-check)]
    (pc/create-resolution-context
     {:connector-refs {:conn/in connector-id}
      :dataset-refs   {:ds/raw   raw-id
                       :ds/clean clean-id}
      :rule-registry  {:non-empty rule}})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-binding-keeps-the-plans-ids
  (testing "given an admitted plan → a valid pipeline with the plan's run id, stage ids and dependencies, the same on every bind"
    (let [admitted (plan/admit request nil)
          bound    (:pipeline (pc/bind-plan admitted (supplied-from request) context))
          again    (:pipeline (pc/bind-plan admitted (supplied-from request) context))
          plan-ids (mapv (juxt :stage/id :stage/dependencies) (:plan/stages admitted))]
      (is (schema/succeeded? (pipeline/validate-pipeline bound)))
      (is (= (:plan/run-id admitted) (:pipeline/id bound)))
      (is (= plan-ids (mapv (juxt :stage/id :stage/dependencies) (:pipeline/stages bound))))
      (is (= bound again)))))

(deftest ^{:stratum 2} test-built-in-rules-are-rebuilt-on-each-bind
  (testing "given a plan with a built-in rule bound twice → the same pipeline without check fns, and a new check fn each time"
    (let [required  [{:rule/type :required :rule/field :id}]
          admitted  (plan/admit (assoc-in request
                                          [:request/pipeline :pipeline/stages 1 :stage/config :stage/quality-pack :pack/rules]
                                          required)
                                nil)
          built-ins (assoc context :rule-registry (pc/resolve-rules (pc/create-rule-registry)))
          bound     (:pipeline (pc/bind-plan admitted (supplied-from request) built-ins))
          again     (:pipeline (pc/bind-plan admitted (supplied-from request) built-ins))
          check-fn  (fn [p] (get-in (stage-named p check-name) [:stage/config :stage/quality-pack :pack/rules 0 :rule/check-fn]))]
      (is (fn? (check-fn bound)))
      (is (not (identical? (check-fn bound) (check-fn again))))
      (is (= (without-check-fns bound) (without-check-fns again))))))

(deftest ^{:stratum 2} test-binding-resolves-the-workers-refs
  (testing "given this worker's refs, rules and environment → each stage resolved against them, placeholders interpolated"
    (let [bound  (:pipeline (pc/bind-plan (plan/admit request nil) (supplied-from request) context))
          ingest (stage-named bound ingest-name)
          check  (stage-named bound check-name)
          [rule] (get-in check [:stage/config :stage/quality-pack :pack/rules])]
      (is (= connector-id (:stage/connector-ref ingest)))
      (is (= [raw-id] (:stage/output-datasets ingest)))
      (is (= [[raw-id] [clean-id]] ((juxt :stage/input-datasets :stage/output-datasets) check)))
      (is (= {:search-path (System/getenv host-variable)} (:stage/config ingest)))
      (is (fn? (:rule/check-fn rule))))))

(deftest ^{:stratum 2} test-binding-ignores-the-callers-printer
  (testing "given a plan admitted with namespace-map printing on and bound with it off, or the reverse → the admitted environment binds"
    (doseq [[admit-form bind-form] [[true false] [false true]]]
      (let [admitted (binding [*print-namespace-maps* admit-form] (plan/admit request nil))
            result   (binding [*print-namespace-maps* bind-form]
                       (pc/bind-plan admitted (supplied-from request) context))]
        (is (schema/succeeded? result) (pr-str [admit-form bind-form]))))))

(deftest ^{:stratum 2} test-inadmissible-environment-or-inputs-are-refused
  (testing "given an environment or inputs admission would refuse as a value, even one hashing like the admitted one → an :invalid-input failure naming which"
    (let [admitted (plan/admit (assoc-in request [:request/inputs :s] #{1.0}) nil)
          supplied (assoc-in (supplied-from request) [:inputs :s] #{1.0})]
      (is (schema/succeeded? (pc/bind-plan admitted supplied context)))
      (doseq [[field other]
              [[:inputs (assoc-in supplied [:inputs :s] #{1 1.0})]
               [:inputs (assoc-in supplied [:inputs :at] #{(java.time.Instant/ofEpochMilli 0) (java.util.Date. 0)})]
               [:inputs (assoc-in supplied [:inputs :m] #{['z 3384305661] ['a/b 689403205] [true 2737266358]})]
               [:environment (assoc-in supplied [:environment :state] (atom 0))]]]
        (let [result (pc/bind-plan admitted other context)]
          (is (schema/failed? result) (pr-str other))
          (is (= field (:bind/not-plain-data result)) (pr-str other))
          (is (= :invalid-input (get-in result [:anomaly :anomaly/type])) (pr-str other)))))))

(deftest ^{:stratum 2} test-admitted-environment-of-the-wrong-shape-is-refused
  (testing "given an admitted environment whose :env/stages does not map stage names to config maps, supplied unchanged → an :invalid-input failure, not a throw"
    (doseq [stages [{ingest-name 42} [ingest-name] #{ingest-name}]]
      (let [shaped   (assoc-in request [:request/environment :env/stages] stages)
            admitted (plan/admit shaped nil)
            result   (pc/bind-plan admitted (supplied-from shaped) context)]
        (is (schema/failed? result) (pr-str stages))
        (is (= :environment (:bind/malformed result)) (pr-str stages))
        (is (= :invalid-input (get-in result [:anomaly :anomaly/type])) (pr-str stages))))))

(deftest ^{:stratum 2} test-admitted-stage-of-the-wrong-shape-is-refused
  (testing "given an admitted stage whose config is not a map or whose datasets are not a list → an :invalid-input failure, not a throw"
    (doseq [[field value] [[:stage/config 42]
                           [:stage/config "flat"]
                           [:stage/input-datasets :ds/raw]
                           [:stage/output-datasets 7]]]
      (let [shaped   (assoc-in request [:request/pipeline :pipeline/stages 1 field] value)
            admitted (plan/admit shaped nil)
            result   (pc/bind-plan admitted (supplied-from shaped) context)]
        (is (schema/failed? result) (pr-str [field value]))
        (is (= :plan (:bind/malformed result)) (pr-str [field value]))
        (is (= :invalid-input (get-in result [:anomaly :anomaly/type])) (pr-str [field value]))))))

(deftest ^{:stratum 2} test-other-environment-or-inputs-are-refused
  (testing "given an environment or inputs other than the admitted ones → an :invalid-input failure naming which"
    (let [admitted (plan/admit request nil)
          supplied (supplied-from request)]
      (doseq [[field other]
              [[:environment (assoc-in supplied [:environment :env/stages ingest-name :search-path] (System/getenv host-variable))]
               [:environment (dissoc supplied :environment)]
               [:inputs (assoc-in supplied [:inputs :as-of] "2026-12-11")]
               [:inputs (dissoc supplied :inputs)]]]
        (let [result (pc/bind-plan admitted other context)]
          (is (schema/failed? result) (pr-str other))
          (is (= field (:bind/mismatch result)) (pr-str other))
          (is (= :invalid-input (get-in result [:anomaly :anomaly/type])) (pr-str other)))))))
