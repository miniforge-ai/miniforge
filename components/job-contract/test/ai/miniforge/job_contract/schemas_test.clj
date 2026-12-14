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
(ns ai.miniforge.job-contract.schemas-test
  "Each /v1 body has a JSON Schema document spelled as the wire spells
   it, and the service descriptor lists a digest a client can check each
   document against."
  (:require
   [ai.miniforge.job-contract.fixtures :as f]
   [ai.miniforge.job-contract.interface :as contract]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [clojure.walk :as walk])
  (:import
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private names
  ["artifact" "artifacts" "control-request" "control-status" "error-body" "events-page" "job" "job-ref" "receipts"
   "service-descriptor" "submit-request" "workflows"])

(defn- ^{:stratum 0} sha256
  [^String text]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text StandardCharsets/UTF_8))]
    (format "%064x" (BigInteger. 1 digest))))

(defn- ^{:stratum 0} sorted-tree
  [node]
  (if (map? node) (into (sorted-map) node) node))

(defn- ^{:stratum 0} parsed
  [name]
  (json/parse-string (contract/schema-document name)))

(defn- ^{:stratum 0} patterns
  "Every `pattern` in the document `doc`."
  [doc]
  (keep #(when (map? %) (get % "pattern")) (tree-seq coll? seq doc)))

(deftest ^{:stratum 0} test-unknown-schema-is-not-found
  (testing "given a name no body has → not found, naming only the name asked for"
    (doseq [name ["jobs" "Job" "" nil]]
      (let [refusal (contract/schema-document name)]
        (is (= {:anomaly/type :not-found :anomaly/data {:schema/name name}}
               (select-keys refusal [:anomaly/type :anomaly/data])))
        (is (not (and (seq name) (str/includes? (:anomaly/message refusal) name))) name)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-descriptor-lists-every-document
  (testing "given the descriptor → the accepted revisions and, per body, the SHA-256 of the text served"
    (let [{:keys [api-versions schema-digests]} contract/service-descriptor]
      (is (= ["1.0"] api-versions))
      (is (= names (sort (keys schema-digests))))
      (doseq [name names]
        (is (= (sha256 (contract/schema-document name)) (get schema-digests name)) name))))
  (testing "given the descriptor written → document names kept as they are served"
    (let [wire (json/parse-string (contract/write-value contract/ServiceDescriptor contract/service-descriptor))]
      (is (= names (sort (keys (get wire "schema_digests"))))))))

(deftest ^{:stratum 1} test-documents-use-the-wire-spelling
  (testing "given the job document → its properties are the keys a written Job holds, closed"
    (let [doc (parsed "job")]
      (is (= #{"run_id" "workflow" "created_at" "revision" "history_hash" "policy_revision" "execution"
               "environment" "domain" "delivery" "cancellation" "cleanup" "pending_approvals" "controls"}
             (set (keys (get doc "properties")))))
      (is (false? (get doc "additionalProperties")))
      (is (= {"type" "string" "format" "date-time"} (get-in doc ["properties" "created_at"])))
      (is (= "http://json-schema.org/draft-07/schema#" (get doc "$schema")))))
  (testing "given the control request → snake_case required names and enum values"
    (let [doc (parsed "control-request")
          shape (get-in doc ["allOf" 0])]
      (is (contains? (set (get shape "required")) "control_id"))
      (is (= ["acceptance_decision" "approval_decision" "cancel" "input"]
             (get-in shape ["properties" "kind" "enum"]))))))

(deftest ^{:stratum 1} test-documents-are-portable-json-schema
  (testing "given every document → ECMA-262 patterns, finite numbers, no internal names, canonical text"
    (doseq [name names
            :let [text (contract/schema-document name)
                  doc (json/parse-string text)]]
      (is (every? #(and (str/starts-with? % "^") (str/ends-with? % "$")) (patterns doc)) name)
      (is (not-any? #(str/includes? % "\\A") (patterns doc)) name)
      (is (not (str/includes? text "Infinity")) name)
      (is (not (str/includes? text "ai.miniforge")) name)
      (is (= text (json/generate-string (walk/postwalk sorted-tree doc))) name)))
  (testing "given a pattern from a document → it accepts and refuses what the contract does"
    (let [pattern (re-pattern (get-in (parsed "job") ["properties" "history_hash" "pattern"]))]
      (is (re-find pattern f/digest))
      (is (not (re-find pattern (str/upper-case f/digest)))))))
