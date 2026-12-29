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
(ns ai.miniforge.etl.qualification.record-outcomes-integration-test
  "The record outcomes gate passes every criterion through the
   qualification harness, and its scenario reports what it ran. It runs
   every fixture through the ETL entry point, which takes around a second,
   so the test lives in this project."
  (:require
   [ai.miniforge.etl.qualification.files :refer [with-temp-dir]]
   [ai.miniforge.etl.qualification.record-outcomes :as record-outcomes]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-observe :as observe]
   [ai.miniforge.etl.qualification.record-outcomes-pipelines :as pipelines]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pinned-build
  "A clean build whose commit id and dependency hash are zeros, 40 and 64
   hex digits, so the harness can give a pass verdict on a dirty working
   tree."
  {:build/git-sha   "0000000000000000000000000000000000000000"
   :build/clean?    true
   :build/deps-hash "0000000000000000000000000000000000000000000000000000000000000000"})

(def ^{:stratum 0} ^:private output
  "The scenario's output, from one run of every fixture that the tests share."
  (delay (record-outcomes/scenario)))

(def ^{:stratum 0} ^:private fixtures-run
  "Every fixture the gate runs: the deliveries in order, then the faults."
  (into fx/deliveries observe/faults))

(defn- ^{:stratum 0} declared-pack
  "[fixture-id pack]: the pipeline and environment `fixture` declares."
  [fixture]
  [(:fixture/id fixture) (pipelines/pack fixture pipelines/input-name)])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-gate-in
  "The harness's result for the gate, with its report under `dir`."
  [dir]
  (qualification/run-gate! record-outcomes/gate
                           (fn [] @output)
                           {:out-dir  (str dir)
                            :build-fn (constantly pinned-build)
                            :command  ["bb" "qualify" "pipeline/record-outcomes"]}))

(deftest ^{:stratum 1} test-scenario-reports-what-it-ran
  (testing "given the gate's fixtures → the scenario reports the records, each fixture it ran and the pack it declares"
    (let [{:scenario/keys [fixtures config]} @output]
      (is (= {:records fx/records :runs fixtures-run} fixtures))
      (is (= {:packs (into {} (map declared-pack) fixtures-run)} config)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-gate-passes-through-the-harness
  (testing "given a clean build → the harness accepts the output and every criterion passes, in gate order"
    (let [result   (with-temp-dir run-gate-in)
          rows     (get-in result [:report :report/criteria])
          criteria (:gate/criteria record-outcomes/gate)]
      (is (some? (:paths result)) (pr-str (dissoc result :report)))
      (is (= :verdict/pass (get-in result [:report :report/verdict])))
      (is (= (mapv (juxt :criterion/id (constantly :status/pass)) criteria)
             (mapv (juxt :criterion/id :criterion/status) rows))))))
