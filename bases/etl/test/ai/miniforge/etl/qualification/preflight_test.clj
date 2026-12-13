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
  "The preflight gate scenario passes every criterion on this workspace
   through the qualification harness, and each criterion fails when the
   evidence it judges is wrong."
  (:require
   [ai.miniforge.etl.qualification.preflight :as preflight]
   [ai.miniforge.etl.qualification.preflight-criteria :as criteria]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.qualification.preflight-observe :as observe]
   [ai.miniforge.etl.qualification.preflight-runs :as runs]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pinned-build
  "A clean build at a fixed commit, so the harness can give a pass verdict
   on a dirty working tree."
  {:build/git-sha   (apply str (repeat 40 "0"))
   :build/clean?    true
   :build/deps-hash (apply str (repeat 64 "0"))})

(defn- ^{:stratum 0} middle? [stage-run]
  (= (:middle fx/stage-names) (:stage/name stage-run)))

(defn- ^{:stratum 0} drop-receipt [stage-run] (dissoc stage-run :pass-through?))

(defn- ^{:stratum 0} as-configuration-error [stage-run] (assoc stage-run :error-kind :configuration))

(defn- ^{:stratum 0} as-threw [stage-run] (assoc stage-run :rule-errors [:rule/threw]))

(defn- ^{:stratum 0} drop-problem-kind [docs] (str/replace docs "`:transform/unresolved`" ""))

(defn- ^{:stratum 0} drop-source-calls [run] (dissoc run :source-calls))

(defn- ^{:stratum 0} drop-sink-calls [run] (dissoc run :sink-calls))

(defn- ^{:stratum 0} drop-published [run] (dissoc run :published?))

(defn- ^{:stratum 0} drop-quality [stage-run] (dissoc stage-run :quality))

(defn- ^{:stratum 0} rejected-nothing [stage-run]
  (update stage-run :quality assoc :passed (count fx/input-records) :failed 0 :violations []))

(def ^{:stratum 0} ^:private observed (delay (observe/observe (runs/workspace-root))))

(deftest ^{:stratum 0} test-gate-is-registered
  (testing "the gate is valid, and bb qualify launches this namespace for its id"
    (let [registry (edn/read-string (slurp (io/file (runs/workspace-root) "resources/qualification/gates.edn")))
          entry    (get registry (:gate/id preflight/gate))]
      (is (m/validate qualification/Gate preflight/gate))
      (is (= 'ai.miniforge.etl.qualification.preflight (:ns entry)))
      (is (some? (ns-resolve (:ns entry) '-main))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} on-middle
  "Apply `f` to the middle stage's run."
  [f]
  (fn [stage-runs] (mapv #(if (middle? %) (f %) %) stage-runs)))

(deftest ^{:stratum 1} test-gate-passes-through-the-harness
  (testing "given this workspace and a clean build → the harness accepts the output and every criterion passes, in gate order"
    (runs/with-temp-dir
      (fn [dir]
        (let [scenario #(preflight/scenario (runs/workspace-root))
              opts     {:out-dir  (str dir)
                        :build-fn (constantly pinned-build)
                        :command  ["bb" "qualify" "pipeline/preflight"]}
              result   (qualification/run-gate! preflight/gate scenario opts)
              rows     (get-in result [:report :report/criteria])]
          (is (some? (:paths result)) (pr-str (dissoc result :report)))
          (is (= :verdict/pass (get-in result [:report :report/verdict])))
          (is (= (mapv :criterion/id (:gate/criteria preflight/gate)) (mapv :criterion/id rows)))
          (doseq [row rows]
            (is (= :status/pass (:criterion/status row)) (pr-str (dissoc row :criterion/faults)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-criteria-fail-on-wrong-evidence
  (testing "given evidence a fixture did the wrong thing → that criterion fails with a reason"
    (doseq [[criterion path tamper label]
            [[criteria/before-io [:runner :resolved-transform] (constantly nil) "control missing"]
             [criteria/before-io [:runner :spawned-pass-through-child :success?] (constantly false) "spawn control did not run"]
             [criteria/before-io [:runner :sink-without-publish-role :source-calls] (constantly [:connect]) "source opened"]
             [criteria/before-io [:runner :unresolved-transform :scheduled?] (constantly true) "fault scheduled"]
             [criteria/structured-refusal [:runner :unresolved-transform :sink-calls] (constantly [:connect]) "sink opened"]
             [criteria/structured-refusal [:etl :unknown-quality-rule :published?] (constantly true) "ETL published"]
             [criteria/structured-refusal [:etl :unresolved-spawn-fn :problems] (constantly []) "ETL named no problem"]
             [criteria/structured-refusal [:etl :unresolved-transform :problems 0 :stage/id] (constantly "Middle") "ETL stage id not a UUID"]
             [criteria/explicit-pass-through [:runner :pass-through-normalize :stage-runs] (on-middle drop-receipt) "no receipt"]
             [criteria/explicit-pass-through [:etl :pass-through-validate :stage-runs] (on-middle drop-receipt) "no ETL receipt"]
             [criteria/explicit-pass-through [:runner :spawned-pass-through-child :success?] (constantly false) "declared child failed"]
             [criteria/explicit-pass-through [:runner :spawned-child-without-processing :success?] (constantly true) "child ran"]
             [criteria/rule-execution-error [:runner :rule-throws :stage-runs] (on-middle as-configuration-error) "wrong error kind"]
             [criteria/rule-execution-error [:runner :rule-malformed-verdict :stage-runs] (on-middle as-threw) "wrong rule-error kind"]
             [criteria/rule-execution-error [:runner :rule-rejects-first :stage-runs] (on-middle as-threw) "rejection as rule error"]
             [criteria/rule-execution-error [:runner :rule-rejects-first :stage-runs] (on-middle rejected-nothing) "rejecting rule rejected nothing"]
             [criteria/rule-execution-error [:runner :rule-accepts :stage-runs] (on-middle drop-quality) "no quality report"]
             [criteria/structured-refusal [:runner :unresolved-transform] drop-source-calls "source calls not recorded"]
             [criteria/structured-refusal [:runner :unresolved-transform] drop-sink-calls "sink calls not recorded"]
             [criteria/before-io [:runner :sink-without-publish-role] drop-sink-calls "refusal sink calls not recorded"]
             [criteria/structured-refusal [:etl :unresolved-transform] drop-published "ETL output not recorded"]
             [criteria/explicit-pass-through [:runner :spawned-child-without-processing] drop-sink-calls "refused child sink calls not recorded"]
             [criteria/rule-execution-error [:runner :rule-throws] drop-sink-calls "rule fault sink calls not recorded"]
             [criteria/shipped-packs [:packs] rest "a pack's result missing"]
             [criteria/shipped-packs [:packs 0 :valid?] (constantly false) "pack invalid"]
             [criteria/shipped-packs [:unlisted-packs] (constantly ["packs/data-foundry/new/pipelines/new.edn"]) "unlisted pack"]
             [criteria/stage-docs [:docs] drop-problem-kind "problem kind undocumented"]
             [criteria/stage-docs [:docs] (constantly nil) "no user guide"]]]
      (let [r (criterion (update-in @observed path tamper))]
        (is (= :status/fail (:criterion/status r)) label)
        (is (string? (:criterion/reason r)) label)))))
