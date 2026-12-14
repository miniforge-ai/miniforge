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
(ns ai.miniforge.pipeline.record-id-test
  "A pipeline may declare the field, or the fields, that identify a record,
   and whether a run may leave records out."
  (:require
   [ai.miniforge.pipeline.interface :as pipeline]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} validated
  "Validate a one-stage pipeline that declares `record-id` and, when given,
   `publication`."
  [record-id & [publication]]
  (pipeline/validate-pipeline
   {:pipeline/id              #uuid "0d1c2b3a-4f5e-4a6b-8c7d-9e0f1a2b3c4d"
    :pipeline/publication     publication
    :pipeline/name            "Named records"
    :pipeline/version         "1.0.0"
    :pipeline/mode            :full-refresh
    :pipeline/record-id       record-id
    :pipeline/stages          [{:stage/id              #uuid "1e2d3c4b-5a69-4788-9a8b-7c6d5e4f3a2b"
                                :stage/name            "Ingest"
                                :stage/family          :ingest
                                :stage/connector-ref   :source
                                :stage/input-datasets  []
                                :stage/output-datasets [#uuid "2f3e4d5c-6b7a-4899-8a9b-0c1d2e3f4a5b"]
                                :stage/dependencies    []}]
    :pipeline/input-datasets  []
    :pipeline/output-datasets []}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-record-ids-a-pipeline-may-declare
  (doseq [record-id [nil :id [:series :date]]]
    (testing (str "a record id of " (pr-str record-id) " → valid")
      (is (= {:success? true} (validated record-id))))))

(deftest ^{:stratum 1} test-record-ids-that-are-refused
  (doseq [record-id ["id" [] [:series "date"] #{:id}]]
    (testing (str "a record id of " (pr-str record-id) " → refused, naming the field")
      (let [{:keys [success? errors]} (validated record-id)]
        (is (false? success?))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) ":pipeline/record-id"))))))

(deftest ^{:stratum 1} test-publication-policies
  (testing "a known policy → valid"
    (is (= {:success? true} (validated nil :require-complete)))
    (is (= {:success? true} (validated :id :allow-partial))))
  (testing ":allow-partial with no record id → refused, since the records left out would have no name"
    (is (str/includes? (str (:errors (validated nil :allow-partial))) ":pipeline/record-id")))
  (testing "a policy that does not exist → refused"
    (is (false? (:success? (validated :id :best-effort))))))
