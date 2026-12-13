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
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} artifact-id #uuid "00000000-0000-0000-0000-000000000073")

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

(defn- ^{:stratum 0} artifact-reference [id sha256 size-bytes]
  {:artifact-id id :sha256 sha256 :size-bytes size-bytes :media-type "text/plain"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} projected [operation]
  (let [artifact (artifact-reference artifact-id digest 1)]
    (case operation
      :artifact artifact
      :artifacts {:artifacts [artifact]}
      :receipts {:receipts [{:receipt-id artifact-id :kind "environment-release" :recorded-at f/t0 :sha256 digest}]})))

(deftest ^{:stratum 1} test-artifact-content-matches-the-authorized-reference
  (let [body (byte-array [102 111 111])
        released (artifact-reference artifact-id "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae" 3)
        called (atom [])
        reference (atom released)
        revoked? (atom false)
        revoke-on-metadata? (atom false)
        read-reference! (fn []
                          (when @revoke-on-metadata? (reset! revoked? true))
                          @reference)
        authorizer (reify identity/Authorizer
                     (authorize [_ acting action resource]
                       (if @revoked?
                         {:decision/allowed? false :decision/reason :denied/revoked :decision/policy-revision "r2"}
                         (identity/authorize f/adapter acting action resource))))
        read! (fn [query]
                (swap! called conj (:evidence/operation query))
                (assoc query :evidence/body
                       (case (:evidence/operation query)
                         :artifact (read-reference!)
                         :artifact-content {:artifact-id artifact-id :bytes body})))
        svc (service/service (f/ports {:authorizer authorizer :evidence-reader read! :artifact-content-limit 4}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "key" (f/body "fictional")) [:job-service/job :run-id])]
    (is (= :anomalies.job-service/not-found
           (anomaly/subtype (service/artifact-content svc (f/as "bob") run-id artifact-id))))
    (is (empty? @called))
    (is (= :anomalies.job-service/artifact-content-unavailable
           (anomaly/subtype (service/artifact-content (assoc svc :artifact-content-limit 2)
                                                        owner run-id artifact-id))))
    (is (= [:artifact] @called))
    (testing "a valid digest is insufficient when the reference has the wrong byte length"
      (swap! reference assoc :size-bytes 4)
      (is (= :anomalies.job-service/invalid-evidence
             (anomaly/subtype (service/artifact-content svc owner run-id artifact-id))))
      (reset! reference released))
    (let [released (service/artifact-content svc owner run-id artifact-id)]
      (is (= [102 111 111] (vec released)))
      (aset-byte body 0 (byte 120))
      (is (= [102 111 111] (vec released)))
      (is (= :anomalies.job-service/invalid-evidence
             (anomaly/subtype (service/artifact-content svc owner run-id artifact-id)))))
    (testing "the content reader is skipped when authorization is revoked after metadata lookup"
      (reset! called [])
      (reset! revoke-on-metadata? true)
      (is (= :anomalies.job-service/not-found
             (anomaly/subtype (service/artifact-content svc owner run-id artifact-id))))
      (is (= [:artifact] @called)))))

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
