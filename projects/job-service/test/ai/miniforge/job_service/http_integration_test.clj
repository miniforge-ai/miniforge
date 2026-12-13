;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.http-integration-test
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.http-fixture :as http]
   [ai.miniforge.job-store.interface :as job-store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.net.http HttpClient]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} first-reader [client port store]
  (let [receipt (http/send! client port "alice" "/v1/jobs" (http/submit-body "generated"))
        id (:run-id (contract/read-value contract/Job (:body receipt)))
        path (str "/v1/jobs/" id)
        limit (+ (System/nanoTime) (.toNanos http/timeout))]
    (is (= 201 (:status receipt)))
    (loop []
      (when (= :admitted (get-in (job-store/read-run store id) [:job-store/run :run/dimensions :execution :state]))
        (when (< (System/nanoTime) limit)
          (Thread/sleep 10)
          (recur))))
    (let [page (http/send! client port "alice" (str path "/events"))
          {:keys [events cursor]} (contract/read-value contract/EventsPage (:body page))]
      (is (= [:running] (mapv :to events)))
      (is (string? cursor))
      [id cursor])))

(defn- ^{:stratum 0} reopened-reader [client port id cursor]
  (let [path (str "/v1/jobs/" id)
        events (str path "/events")
        replay (http/send! client port "alice" "/v1/jobs" (http/submit-body "generated"))
        conflict (http/send! client port "alice" "/v1/jobs" (http/submit-body "changed"))
        forged (http/send! client port "alice" "/v1/jobs" (http/submit-body "generated" ",\"role\":\"owner\""))
        job (contract/read-value contract/Job (:body replay))
        resumed (http/send! client port "alice" (str events "?cursor=" cursor))]
    (is (= [200 409 400] (mapv :status [replay conflict forged])))
    (is (= [id {:state :completed :attempt 1} {:state :none}]
           ((juxt :run-id :execution :domain) job)))
    (is (= [:completed] (mapv :to (:events (contract/read-value contract/EventsPage (:body resumed))))))
    (doseq [actor ["bob" "erin"]
            endpoint [path events]]
      (is (= 404 (:status (http/send! client port actor endpoint)))))
    (is (= 200 (:status (http/send! client port "carol" path))))))

(deftest ^{:stratum 0} test-unsupported-limits-are-refused-before-queuing-work
  (let [root (str (Files/createTempDirectory "resource-limit-qualification" (make-array FileAttribute 0)))
        calls (atom [])]
    (try
      (with-open [client (-> (HttpClient/newBuilder) (.connectTimeout http/timeout) (.build))]
        (http/with-service root calls
          (fn [port store]
            (let [body (http/submit-body "fixture" ",\"resources\":{\"memory_mib\":64}")
                  answer (http/send! client port "alice" "/v1/jobs" body)]
              (is (= 422 (:status answer)))
              (is (= "The configured runner cannot enforce these resource limits"
                     (:message (contract/read-value contract/ErrorBody (:body answer)))))
              (doseq [tenant-id (keys (:directory/tenants caller/conformance-scenario))]
                (is (empty? (job-store/list-runs store [(str tenant-id)]))))))))
      (is (empty? @calls))
      (finally (http/remove-fixture! root)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-reopened-hosted-service-preserves-authoritative-history
  (testing "a fictional signed client can reconnect without duplicating the worker or widening access"
    (let [root (str (Files/createTempDirectory "job-service-http" (make-array FileAttribute 0)))
          calls (atom [])]
      (try
        (with-open [client (-> (HttpClient/newBuilder) (.connectTimeout http/timeout) (.build))]
          (let [[id cursor] (http/with-service root calls (partial first-reader client))]
            (http/with-service root calls (fn [port _] (reopened-reader client port id cursor)))
            (is (= [[id {"task" "generated"}]] @calls))))
        (finally (http/remove-fixture! root))))))

(comment
  (test-reopened-hosted-service-preserves-authoritative-history))
