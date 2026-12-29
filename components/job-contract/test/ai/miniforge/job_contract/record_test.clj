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
(ns ai.miniforge.job-contract.record-test
  "Response records project to flat snake_case JSON with ISO-8601 instants
   and read back equal. A record holding a field or state the contract does
   not declare is never written."
  (:require
   [ai.miniforge.job-contract.fixtures :as f]
   [ai.miniforge.job-contract.interface :as contract]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-id #uuid "0f8fad5b-d9cb-469f-a165-70867728950e")

(def ^{:stratum 0} ^:private at
  "Microsecond precision, as `Instant/now` gives on current JVMs."
  (Instant/parse "2026-12-10T09:30:00.123456Z"))

(def ^{:stratum 0} ^:private cursor (str "3." f/digest))

(def ^{:stratum 0} ^:private largest-position
  "The largest position a cursor spells: 18 digits, so every position fits a long."
  999999999999999999)

(deftest ^{:stratum 0} test-media-type-essence-normalizes-source-parameters
  (is (= "text/plain" (contract/media-type-essence "TEXT/PLAIN; charset=UTF-8")))
  (is (= "application/json" (contract/media-type-essence "Application/JSON")))
  (is (nil? (contract/media-type-essence "text/plain; charset=UTF-8\r\n")))
  (is (nil? (contract/media-type-essence "/text"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} event
  "An event entering `to` in `dimension`, with `extra` fields merged in."
  [dimension to & {:as extra}]
  (merge {:dimension dimension :to to :at at} extra))

(defn- ^{:stratum 1} job
  "A job whose candidate waits for approval, with `overrides` merged in."
  [& {:as overrides}]
  (merge {:run-id            run-id
          :workflow          {:id "widget-fix" :version "1.2.0"}
          :created-at        at
          :revision          7
          :history-hash      f/digest
          :policy-revision   "bundle-42"
          :execution         {:state :completed :attempt 1}
          :environment       {:state :released}
          :domain            {:state :candidate :candidate-hash f/digest}
          :delivery          {:state :none}
          :cancellation      {}
          :cleanup           {:requested-at at :applied-at at :outcome :uncertain}
          :pending-approvals [{:approval-id run-id :gate "review" :candidate-hash f/digest
                               :policy-revision "bundle-42" :expires-at at}]
          :controls          [{:control-id run-id :kind :approval-decision :state :queued :requested-at at}]}
         overrides))

(deftest ^{:stratum 1} test-evidence-reference-records
  (let [artifact {:artifact-id run-id :sha256 f/digest :size-bytes 0 :media-type "application/json"}
        receipt {:receipt-id run-id :sha256 f/digest :kind "environment-release" :recorded-at at}]
    (doseq [[schema record] [[contract/ArtifactRef artifact]
                             [contract/Artifacts {:artifacts [artifact]}]
                             [contract/Receipts {:receipts [receipt]}]]]
      (is (= record (contract/read-value schema (contract/write-value schema record)))))
    (is (= :fault (:anomaly/type (contract/write-value contract/ArtifactRef (assoc artifact :size-bytes -1)))))
    (is (= :fault (:anomaly/type (contract/write-value contract/ArtifactRef (assoc artifact :media-type "text/html\n")))))
    (is (= :fault (:anomaly/type (contract/write-value contract/Receipts
                                                       {:receipts [(assoc receipt :accepted true)]}))))))

(deftest ^{:stratum 1} test-cursor-reads-back
  (testing "given a cursor the service spelled → its position and hash, the position a long"
    (is (= {:position 3 :history-hash f/digest} (contract/read-cursor (contract/cursor 3 f/digest))))
    (let [{:keys [position]} (contract/read-cursor (contract/cursor largest-position f/digest))]
      (is (= largest-position position))
      (is (instance? Long position))))
  (testing "given no cursor text, a malformed one or one too long for a long → invalid, nothing read"
    (doseq [bad [nil "" (str "01." f/digest) (contract/cursor (inc largest-position) f/digest)
                 (contract/cursor 1 "ab")]]
      (let [refusal (contract/read-cursor bad)]
        (is (= {:anomaly/type :invalid-input :anomaly/data {}} (select-keys refusal [:anomaly/type :anomaly/data]))
            (pr-str bad))
        (is (not (and (seq bad) (str/includes? (:anomaly/message refusal) bad))) (pr-str bad))))))

(deftest ^{:stratum 1} test-cursor-spelling
  (testing "given a position and a history hash → one canonical spelling, which fits a long"
    (is (every? (partial m/validate contract/Cursor)
                [(str "0." f/digest) cursor (str largest-position "." f/digest)]))
    (doseq [bad [(str "03." f/digest) (str "-1." f/digest) (str "1." (str/upper-case f/digest))
                 (str (inc largest-position) "." f/digest) (str "1" f/digest) (str "1." f/digest "\n") "1."]]
      (is (not (m/validate contract/Cursor bad)) bad))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-records-round-trip
  (testing "given each response record → JSON that reads back as the same value"
    (doseq [[schema value] [[contract/Job (job)]
                            [contract/WorkflowDescriptor
                             {:id "widget-fix" :version "1.2.0" :description "Fix a failing widget test."
                              :input-schema {"type" "object" "required" ["prompt"]}}]
                            [contract/WorkflowDescriptor {:id "widget-fix" :version "2.0.0" :input-schema {}}]
                            [contract/ServiceDescriptor
                             {:api-versions ["1.0"] :schema-digests {"submit-request" f/digest}}]
                            [contract/ErrorBody {:error :not-write-ready :message "The job store is not available."}]
                            [contract/ErrorBody {:error :internal :message "The service failed."}]
                            [contract/ErrorBody {:error :timeout :message "The service did not answer in time."}]
                            [contract/JobRef {:run-id run-id}]
                            [contract/Workflows {:workflows [{:id "widget-fix" :version "1.2.0" :input-schema {}}]}]
                            [contract/Workflows {:workflows []}]
                            [contract/EventsPage {:events [] :cursor (str "0." f/digest)}]
                            [contract/EventsPage
                             {:events [(event :execution :running)
                                       (event :domain :candidate :candidate-hash f/digest)
                                       (event :control :queued :control-id run-id :kind :approval-decision
                                              :decision :approve)]
                              :cursor cursor}]]]
      (is (= value (contract/read-value schema (contract/write-value schema value))) (pr-str value)))))

(deftest ^{:stratum 2} test-job-wire-spelling
  (testing "given a job → snake_case keys and enum values, ISO-8601 instants, string uuids, nothing more"
    (let [wire (json/parse-string (contract/write-value contract/Job (job)))]
      (is (= #{"run_id" "workflow" "created_at" "revision" "history_hash" "policy_revision" "execution"
               "environment" "domain" "delivery" "cancellation" "cleanup" "pending_approvals" "controls"}
             (set (keys wire))))
      (is (= (str run-id) (get wire "run_id")))
      (is (= "2026-12-10T09:30:00.123456Z" (get wire "created_at")))
      (is (= {"id" "widget-fix" "version" "1.2.0"} (get wire "workflow")))
      (is (= {"state" "completed" "attempt" 1} (get wire "execution")))
      (is (= "approval_decision" (get-in wire ["controls" 0 "kind"]))))))

(deftest ^{:stratum 2} test-undeclared-content-is-never-written
  (testing "given an undeclared field or state, or a field inside a closed part → a fault, no text"
    (doseq [value [(job :tenant-id run-id)
                   (job :domain {:state :approved})
                   (job :execution {:state :completed :attempt 1 :accepted true})]]
      (is (= :fault (:anomaly/type (contract/write-value contract/Job value))) (pr-str value))))
  (testing "given a workflow list without its workflows, or a job ref, list or page with a field added → a fault"
    (doseq [[schema value] [[contract/Workflows {}]
                            [contract/Workflows {:workflows [] :tenant-id run-id}]
                            [contract/JobRef {:run-id run-id :tenant-id run-id}]
                            [contract/EventsPage {:events [] :cursor cursor :tenant-id run-id}]]]
      (is (= :fault (:anomaly/type (contract/write-value schema value))) (pr-str value)))))

(deftest ^{:stratum 2} test-policy-revision-is-opaque
  (testing "given a job or a pending approval whose revision has a space → a fault, no text"
    (doseq [value [(job :policy-revision "bundle 42")
                   (update-in (job) [:pending-approvals 0] assoc :policy-revision "bundle 42")]]
      (is (= :fault (:anomaly/type (contract/write-value contract/Job value))) (pr-str value)))))

(deftest ^{:stratum 2} test-record-reading-is-strict
  (testing "given an impossible date, an instant without a zone or a hyphenated key → invalid"
    (let [text (contract/write-value contract/Job (job))]
      (doseq [bad [(str/replace text "2026-12-10T09:30:00.123456Z" "2026-02-30T09:30:00Z")
                   (str/replace text "2026-12-10T09:30:00.123456Z" "2026-12-10T09:30:00")
                   (str/replace text "\"run_id\"" "\"run-id\"")]]
        (is (= :invalid-input (:anomaly/type (contract/read-value contract/Job bad))) bad)))))

(deftest ^{:stratum 2} test-event-wire-spelling
  (testing "given a decision control's queued event → flat snake_case keys and values"
    (let [page {:events [(event :control :queued :control-id run-id :kind :approval-decision :decision :approve)]
                :cursor cursor}
          wire (json/parse-string (contract/write-value contract/EventsPage page))]
      (is (= {"events" [{"dimension" "control" "to" "queued" "at" "2026-12-10T09:30:00.123456Z"
                         "control_id" (str run-id) "kind" "approval_decision" "decision" "approve"}]
              "cursor" cursor}
             wire)))))

(deftest ^{:stratum 2} test-event-enters-a-state-of-its-dimension
  (testing "given an event entering another dimension's or an unknown state, or with an undeclared field → a fault"
    (doseq [bad [(event :execution :candidate) (event :delivery :queued) (event :domain :approved)
                 (event :execution :running :tenant-id run-id)]]
      (is (= :fault (:anomaly/type (contract/write-value contract/EventsPage {:events [bad] :cursor cursor})))
          (pr-str bad)))))
