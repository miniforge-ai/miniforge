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
(ns ai.miniforge.job-service.evidence-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} artifact-id #uuid "00000000-0000-0000-0000-000000000073")

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} projected [operation]
  (let [artifact {:artifact-id artifact-id :sha256 digest :size-bytes 1 :media-type "text/plain"}]
    (case operation
      :artifact artifact
      :artifacts {:artifacts [artifact]}
      :receipts {:receipts [{:receipt-id artifact-id :kind "environment-release" :recorded-at f/t0 :sha256 digest}]})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-evidence-reads-bind-authorization-and-reference
  (let [ledger (store/memory-store)
        checked (atom [])
        change (atom identity)
        read! (fn [query]
                (swap! checked conj query)
                (@change (assoc query :evidence/body (projected (:evidence/operation query)))))
        svc (service/service (f/ports {:store ledger :evidence-reader read!}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "key" (f/body "fictional")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (testing "access checks run before any evidence lookup"
      (doseq [actor ["bob" "erin"]]
        (is (= :anomalies.job-service/not-found
               (anomaly/subtype (service/artifacts svc (f/as actor) run-id))))
        (is (= :anomalies.job-service/not-found
               (anomaly/subtype (service/receipts svc (f/as actor) run-id)))))
      (is (empty? @checked)))
    (testing "a trusted reader receives the precise run and scope"
      (is (= (projected :artifacts) (service/artifacts svc owner run-id)))
      (is (= (projected :artifact) (service/artifact svc owner run-id artifact-id)))
      (is (= (projected :receipts) (service/receipts svc owner run-id)))
      (is (= (repeat 3 [run-id scope]) (map (juxt :evidence/run-id :evidence/scope) @checked))))
    (testing "a mismatched record or an embedded acceptance claim fails closed"
      (reset! change #(assoc % :evidence/scope ["other-tenant"]))
      (is (= :anomalies.job-service/invalid-evidence (anomaly/subtype (service/artifacts svc owner run-id))))
      (reset! change #(assoc-in % [:evidence/body :artifact-id] (random-uuid)))
      (is (= :anomalies.job-service/invalid-evidence (anomaly/subtype (service/artifact svc owner run-id artifact-id))))
      (reset! change #(assoc-in % [:evidence/body :receipts 0 :accepted] true))
      (is (= :anomalies.job-service/invalid-evidence (anomaly/subtype (service/receipts svc owner run-id))))
      (reset! change (constantly "not a record"))
      (is (= :anomalies.job-service/invalid-evidence (anomaly/subtype (service/receipts svc owner run-id)))))))

(comment
  (test-evidence-reads-bind-authorization-and-reference))
