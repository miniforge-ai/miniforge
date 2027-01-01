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
(ns ai.miniforge.agent.reviewer.evidence-gate-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.reviewer.evidence-gate :as evidence-gate]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source-path
  "The changed source file the reviews below cite."
  "components/x/src/ai/x/store.clj")

(def ^{:stratum 0} ^:private spec-input
  "The reviewer's task in the review of a spec's whole change."
  {:task/criteria-evidence? true
   :task/acceptance-criteria ["Entries are logged" "The docs say so"]})

(deftest ^{:stratum 0} every-reason-has-catalog-text-test
  (doseq [k (vals @#'evidence-gate/reason-keys)]
    (is (not= (name k) (msg/t k)) (str k " is missing from the agent message catalog"))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private artifact
  "A change to one source file."
  {:code/files [{:path source-path :action :modify
                 :content "(ns ai.x.store)\n\n(defn save [log entry]\n  (log/append! log entry))\n"}]})

(def ^{:stratum 1} ^:private logged
  "Evidence that the first criterion is met."
  {:criterion 1 :met? true :kind :behavior :file source-path
   :quote "(log/append! log entry)" :name "append!"})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} cited-evidence-test
  (is (= [logged] (evidence-gate/cited-evidence {:review/criteria-evidence [logged]})))
  (is (nil? (evidence-gate/cited-evidence {:review/criteria-evidence logged})))
  (is (nil? (evidence-gate/cited-evidence {}))))

(deftest ^{:stratum 2} approval-must-show-each-criterion-met-test
  (testing "given evidence for every criterion → no finding"
    (is (nil? (evidence-gate/findings (assoc spec-input :task/acceptance-criteria ["Entries are logged"])
                                      artifact {:review/criteria-evidence [logged]} :approved))))
  (testing "given a criterion no entry cites → one finding, naming it and why"
    (let [[finding & more] (evidence-gate/findings spec-input artifact {:review/criteria-evidence [logged]}
                                                   :conditionally-approved)]
      (is (nil? more))
      (is (str/includes? finding "Acceptance criterion 2"))
      (is (str/includes? finding "The docs say so"))
      (is (str/includes? finding "cites no evidence"))))
  (testing "given a citation of a file the change did not touch → a finding naming the file"
    (let [review {:review/criteria-evidence [(assoc logged :file "README.md")]}]
      (is (str/includes? (first (evidence-gate/findings spec-input artifact review :approved))
                         "the cited file README.md is not one the change touched")))))

(deftest ^{:stratum 2} asks-evidence-only-of-a-spec-change-test
  (testing "given the spec's criteria and a changed file → evidence is asked for"
    (is (true? (evidence-gate/asks-evidence? spec-input artifact))))
  (testing "given a DAG task's review, no criteria, or no changed file → it is not"
    (is (false? (evidence-gate/asks-evidence? (dissoc spec-input :task/criteria-evidence?) artifact)))
    (is (false? (evidence-gate/asks-evidence? (dissoc spec-input :task/acceptance-criteria) artifact)))
    (is (false? (evidence-gate/asks-evidence? spec-input {:code/files []})))))

(deftest ^{:stratum 2} gate-checks-only-an-approval-of-a-spec-change-test
  (let [review {:review/criteria-evidence []}]
    (testing "given a rejection → nothing to check"
      (is (nil? (evidence-gate/findings spec-input artifact review :changes-requested))))
    (testing "given a DAG task's review, or no criteria → nothing to check"
      (is (nil? (evidence-gate/findings (dissoc spec-input :task/criteria-evidence?) artifact review :approved)))
      (is (nil? (evidence-gate/findings (dissoc spec-input :task/acceptance-criteria) artifact review :approved))))
    (testing "given a change that touched no file, as for a spec already done → nothing to check"
      (is (nil? (evidence-gate/findings spec-input {:code/files []} review :approved))))))
