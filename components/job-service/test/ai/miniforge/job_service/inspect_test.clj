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
(ns ai.miniforge.job-service.inspect-test
  "Inspect, for principals of caller-identity's conformance scenario: the
   same-tenant rows through its reference Authorizer, the cross-tenant row
   decided by the service before the Authorizer is asked. Every refused
   read answers as an unknown id does."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as job-service]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-store.interface :as job-store]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} answer
  "What a refusal tells its caller, without its time."
  [refusal]
  (select-keys refusal [:anomaly/type :anomaly/subtype :anomaly/message :anomaly/data]))

(defn ^{:stratum 0} timeless
  "The whole anomaly but the instant it was made."
  [refusal]
  (dissoc refusal :anomaly/at))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} inspect-test
  (let [store (job-store/memory-store)
        svc (f/service-on store)
        job (:job-service/job (job-service/submit! svc (f/as "alice") "key-1" (f/body "a")))
        run-id (:run-id job)
        look (fn [who id] (job-service/inspect svc (f/as who) id))]
    (testing "the owner, and a principal granted reads of any run in the tenant, read the run"
      (is (m/validate contract/Job job))
      (is (= [job job] [(look "alice" run-id) (look "carol" run-id)])))
    (testing "a same-tenant read the Authorizer denies equals a read of an id no store holds, as whole values"
      (is (= (timeless (job-service/inspect (f/service-on (job-store/memory-store)) (f/as "bob") run-id))
             (timeless (look "bob" run-id)))))
    (testing "a run of a workflow outside a tenant-wide reader's grants answers as an unknown id does"
      (let [deployed (job-service/submit! svc (f/as "alice") "key-2" (f/deploy "b"))
            deploy-id (get-in deployed [:job-service/job :run-id])]
        (is (= (timeless (job-service/inspect (f/service-on (job-store/memory-store)) (f/as "carol") deploy-id))
               (timeless (look "carol" deploy-id))))))
    (testing "a run in another tenant is not-found even under an Authorizer that would allow the read"
      (is (= :anomalies.job-service/not-found
             (anomaly/subtype (job-service/inspect (job-service/service (f/ports {:store store :authorizer f/allowing}))
                                                   (f/as "erin") run-id)))))
    (testing "a run in another tenant answers as an unknown id does, with only the id asked for"
      (let [unknown (UUID. 9 9)]
        (is (= (assoc-in (answer (look "erin" unknown)) [:anomaly/data :run/id] run-id)
               (answer (look "erin" run-id))
               {:anomaly/type :not-found
                :anomaly/subtype :anomalies.job-service/not-found
                :anomaly/message (refusal/t :anomalies.job-service/not-found)
                :anomaly/data {:run/id run-id :job-service/error :not-found}}))))
    (testing "an unauthenticated request and a malformed id are refused before any run is read"
      (is (= [:anomalies.job-service/not-authenticated :anomalies.job-service/invalid-request]
             (map anomaly/subtype [(look "frank" run-id) (look "alice" "not-a-uuid")]))))))
