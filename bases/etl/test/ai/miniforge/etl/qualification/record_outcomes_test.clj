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
(ns ai.miniforge.etl.qualification.record-outcomes-test
  "The record outcomes gate passes every criterion through the
   qualification harness, and each criterion fails when the evidence it
   judges is wrong or missing."
  (:require
   [ai.miniforge.etl.qualification.files :refer [with-temp-dir workspace-root]]
   [ai.miniforge.etl.qualification.record-outcomes :as record-outcomes]
   [ai.miniforge.etl.qualification.record-outcomes-criteria :as criteria]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pinned-build
  "A clean build at a fixed commit, so the harness can give a pass verdict
   on a dirty working tree."
  {:build/git-sha   (apply str (repeat 40 "0"))
   :build/clean?    true
   :build/deps-hash (apply str (repeat 64 "0"))})

(def ^{:stratum 0} ^:private observed (delay (record-outcomes/observe)))

(def ^{:stratum 0} ^:private outcomes-path [:file :pipeline-run/record-outcomes])

(def ^{:stratum 0} ^:private counts-path [:file :pipeline-run/record-counts])

(def ^{:stratum 0} ^:private delivery-totals-path
  [:file :pipeline-run/record-counts :records/by-delivery "Publish"])

(defn- ^{:stratum 0} as-delivered
  "Every open delivery in `outcomes` reported as delivered."
  [outcomes]
  (mapv #(update % :record/deliveries update-vals (constantly :delivered)) outcomes))

(defn- ^{:stratum 0} as-accepted [outcomes] (mapv #(assoc % :record/verdict :accepted) outcomes))

(defn- ^{:stratum 0} as-unprocessed [outcomes] (mapv #(assoc % :record/processing :failed) outcomes))

(defn- ^{:stratum 0} as-processed [outcomes] (mapv #(assoc % :record/processing :processed) outcomes))

(defn- ^{:stratum 0} as-sent
  "Every outcome in `outcomes` delivered by the publish stage."
  [outcomes]
  (mapv #(assoc-in % [:record/deliveries "Publish"] :delivered) outcomes))

(defn- ^{:stratum 0} in-delivery-runs
  "`observed` with `f` applied to the totals in the file of each run that
   `fx/deliveries` names."
  [f observed]
  (reduce #(update-in %1 [%2 :file :pipeline-run/record-counts] f) observed (map :fixture/id fx/deliveries)))

(defn- ^{:stratum 0} without-rejected [outcomes]
  (into [] (remove (comp #{:rejected} :record/verdict)) outcomes))

(defn- ^{:stratum 0} counted-twice [outcomes] (conj outcomes (first outcomes)))

(defn- ^{:stratum 0} without-verdicts [outcomes] (mapv #(dissoc % :record/verdict) outcomes))

(defn- ^{:stratum 0} without-rules [outcomes] (mapv #(dissoc % :rule/ids) outcomes))

(defn- ^{:stratum 0} completed [stage-runs] (mapv #(assoc % :status :completed :error-kind nil) stage-runs))

(defn- ^{:stratum 0} without-evidence [stage-runs]
  (mapv #(assoc % :rule-errors [] :violations 0 :receipt/problems []) stage-runs))

(defn- ^{:stratum 0} taken-again [taken] (update taken "r-001" inc))

(deftest ^{:stratum 0} test-gate-is-registered
  (testing "the gate is valid, and bb qualify launches this namespace for its id"
    (let [registry (edn/read-string (slurp (io/file (workspace-root) "resources/qualification/gates.edn")))
          entry    (get registry (:gate/id record-outcomes/gate))]
      (is (m/validate qualification/Gate record-outcomes/gate))
      (is (= 'ai.miniforge.etl.qualification.record-outcomes (:ns entry)))
      (is (some? (ns-resolve (:ns entry) '-main))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-gate-passes-through-the-harness
  (testing "given a clean build → the harness accepts the output and every criterion passes, in gate order"
    (with-temp-dir
      (fn [dir]
        (let [result (qualification/run-gate! record-outcomes/gate
                                              record-outcomes/scenario
                                              {:out-dir  (str dir)
                                               :build-fn (constantly pinned-build)
                                               :command  ["bb" "qualify" "pipeline/record-outcomes"]})
              rows   (get-in result [:report :report/criteria])]
          (is (some? (:paths result)) (pr-str (dissoc result :report)))
          (is (= :verdict/pass (get-in result [:report :report/verdict])))
          (is (= (mapv (juxt :criterion/id (constantly :status/pass)) (:gate/criteria record-outcomes/gate))
                 (mapv (juxt :criterion/id :criterion/status) rows))))))))

(deftest ^{:stratum 1} test-criteria-fail-on-wrong-evidence
  (testing "given evidence a run did the wrong thing → that criterion fails with a reason"
    (doseq [[criterion path tamper label]
            [[criteria/every-record (cons :partial outcomes-path) pop "a record missing"]
             [criteria/every-record (cons :recovery outcomes-path) counted-twice "a record counted twice"]
             [criteria/every-record (cons :partial outcomes-path) without-verdicts "no verdicts"]
             [criteria/every-record [:repeatable-recovery] (constantly nil) "a run missing"]
             [criteria/every-record (cons :partial outcomes-path) as-unprocessed "processing failed"]
             [criteria/every-record [:complete-with-rejections :file] (constantly nil) "no file for a refused run"]
             [criteria/every-record [:complete-with-failures :file] (constantly nil) "no file for a failed delivery"]
             [criteria/every-record (cons :duplicate outcomes-path) without-rejected "rejected records missing"]
             [criteria/by-state (cons :partial outcomes-path) as-delivered "unknown reported as delivered"]
             [criteria/by-state (concat [:partial] counts-path [:records/by-verdict :rejected]) dec "totals off"]
             [criteria/policy [:partial :status] (constantly :completed) "partial reported as completed"]
             [criteria/policy [:partial :exit-code] (constantly 0) "partial exits as completed"]
             [criteria/policy (cons :partial outcomes-path) without-rules "rejections without their rules"]
             [criteria/policy [:complete-with-rejections :requests] (constantly [["r-001"]]) "published beside a rejection"]
             [criteria/policy [:complete-with-failures :success?] (constantly true) "failed delivery completed"]
             [criteria/policy [:complete-with-failures :file :pipeline-run/status] (constantly :completed)
              "a file that calls a failed run completed"]
             [criteria/verdict-or-error [:partial :stage-runs] without-evidence "no violations"]
             [criteria/verdict-or-error [:validator-timeout :stage-runs] completed "timeout completed"]
             [criteria/verdict-or-error [:validator-parse-error :requests] (constantly [["r-001"]]) "parse error published"]
             [criteria/verdict-or-error [:validator-timeout :file] (constantly nil) "no file for a timeout"]
             [criteria/verdict-or-error (cons :validator-parse-error outcomes-path) as-accepted "a verdict from no answer"]
             [criteria/verdict-or-error (cons :validator-parse-error counts-path) (constantly nil) "no totals"]
             [criteria/verdict-or-error (cons :validator-timeout outcomes-path) as-processed "timeout processed"]
             [criteria/verdict-or-error (cons :validator-parse-error outcomes-path) as-sent "parse error delivered"]
             [criteria/verdict-or-error (concat [:validator-timeout] counts-path [:records/by-processing])
              (constantly {:processed 100}) "a timeout's totals say processed"]
             [criteria/verdict-or-error (concat [:validator-parse-error] counts-path [:records/by-delivery])
              (constantly {"Publish" {:delivered 100}}) "a parse error's totals say delivered"]
             [criteria/verdict-or-error [:validator-unavailable :problems] (constantly []) "unavailable rule not named"]
             [criteria/receipts [:malformed :stage-runs] without-evidence "malformed receipt not named"]
             [criteria/receipts [:contradictory :success?] (constantly true) "contradictory receipts accepted"]
             [criteria/receipts (cons :duplicate outcomes-path) as-delivered "duplicate receipts confirm"]
             [criteria/receipts [:missing] (constantly nil) "a run missing"]
             [criteria/receipts (cons :partial outcomes-path) as-delivered "open records not named"]
             [criteria/recovery [:recovery :requests] (constantly [["r-081" "r-082" "r-083"]]) "unknown record sent again"]
             [criteria/recovery [:repeatable-recovery :taken] taken-again "confirmed record taken twice"]
             [criteria/recovery [:recovery :status] (constantly :completed) "a partial recovery reported as completed"]
             [criteria/recovery [:repeatable-recovery :exit-code] (constantly 0) "a partial recovery exits as completed"]
             [criteria/recovery [:recovery :file :pipeline-run/status] (constantly :completed)
              "a file that calls a partial recovery completed"]
             [criteria/recovery (concat [:recovery] counts-path [:records/total]) dec "totals changed"]
             [criteria/recovery (concat [:recovery] delivery-totals-path) (constantly {:delivered 90 :failed 2 :unknown 1})
              "the first run's delivery totals"]
             [criteria/recovery (concat [:repeatable-recovery] delivery-totals-path) (constantly nil) "no delivery totals"]
             [criteria/recovery [:recovery :file :pipeline-run/recovers] (constantly nil) "recovery not recorded"]]]
      (let [r (criterion (update-in @observed (vec path) tamper))]
        (is (= :status/fail (:criterion/status r)) label)
        (is (string? (:criterion/reason r)) label)))))

(deftest ^{:stratum 1} test-processing-totals-must-say-processed
  (testing "the files of the run and its two recoveries agree on processing totals that are missing or wrong → fails"
    (doseq [[tamper label] [[#(dissoc % :records/by-processing) "no processing totals"]
                            [#(assoc % :records/by-processing {:failed 100}) "every record failed"]]]
      (let [r (criteria/every-record (in-delivery-runs tamper @observed))]
        (is (= :status/fail (:criterion/status r)) label)
        (is (string? (:criterion/reason r)) label)))))

(comment
  (keys @observed))
