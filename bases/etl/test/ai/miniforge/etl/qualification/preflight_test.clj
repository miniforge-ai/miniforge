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
(ns ai.miniforge.etl.qualification.preflight-test
  "The preflight gate scenario passes every criterion on this workspace, and
   each criterion fails when the evidence it judges is wrong."
  (:require
   [ai.miniforge.etl.qualification.preflight :as preflight]
   [ai.miniforge.etl.qualification.preflight-criteria :as criteria]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} repo-root
  "The workspace root: the nearest directory up from here holding
   workspace.edn."
  []
  (loop [dir (.getAbsoluteFile (io/file "."))]
    (cond
      (nil? dir)                              "."
      (.exists (io/file dir "workspace.edn")) (.getPath dir)
      :else                                   (recur (.getParentFile dir)))))

(defn- ^{:stratum 0} drop-middle-receipt [stage-runs]
  (mapv #(if (= "Middle" (:stage/name %)) (dissoc % :pass-through?) %) stage-runs))

(defn- ^{:stratum 0} middle-as-configuration-error [stage-runs]
  (mapv #(if (= "Middle" (:stage/name %)) (assoc % :error-kind :configuration) %) stage-runs))

(deftest ^{:stratum 0} test-gate-is-valid
  (testing "the gate declares unique criteria with descriptions"
    (is (m/validate qualification/Gate preflight/gate))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private observed (delay (preflight/observe (repo-root))))

(deftest ^{:stratum 1} test-every-criterion-passes
  (testing "given this workspace → valid scenario output, every gate criterion passing, in gate order"
    (let [output  (preflight/scenario (repo-root))
          results (:scenario/results output)]
      (is (m/validate qualification/ScenarioOutput output))
      (is (= (mapv :criterion/id (:gate/criteria preflight/gate)) (mapv :criterion/id results)))
      (doseq [r results]
        (is (= :status/pass (:criterion/status r)) (pr-str (dissoc r :criterion/faults)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-criteria-fail-on-wrong-evidence
  (testing "given evidence a fixture did the wrong thing → that criterion fails with a reason"
    (doseq [[criterion tamper label]
            [[criteria/before-io #(assoc-in % [:runner :resolved-transform :success?] false) "control did not run"]
             [criteria/before-io #(assoc-in % [:runner :sink-without-publish-role :source-calls] [:connect]) "source opened"]
             [criteria/structured-refusal #(assoc-in % [:runner :unresolved-transform :sink-calls] [:connect]) "sink opened"]
             [criteria/structured-refusal #(assoc-in % [:etl :unknown-quality-rule :published?] true) "ETL published"]
             [criteria/structured-refusal #(assoc-in % [:etl :unresolved-spawn-fn :problems] []) "ETL named no problem"]
             [criteria/explicit-pass-through #(update-in % [:runner :pass-through-normalize :stage-runs] drop-middle-receipt) "no receipt"]
             [criteria/explicit-pass-through #(assoc-in % [:runner :spawned-child-without-processing :success?] true) "child ran"]
             [criteria/rule-execution-error #(update-in % [:runner :rule-throws :stage-runs] middle-as-configuration-error) "wrong error kind"]
             [criteria/shipped-packs #(assoc % :unlisted-packs ["packs/data-foundry/new/pipelines/new.edn"]) "unlisted pack"]
             [criteria/stage-docs #(assoc % :docs nil) "no user guide"]]]
      (let [r (criterion (tamper @observed))]
        (is (= :status/fail (:criterion/status r)) label)
        (is (string? (:criterion/reason r)) label)))))
