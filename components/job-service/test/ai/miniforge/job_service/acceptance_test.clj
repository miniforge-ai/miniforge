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
(ns ai.miniforge.job-service.acceptance-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} control-id #uuid "00000000-0000-0000-0000-000000000332")

(defn- ^{:stratum 0} proof-for [{:acceptance/keys [run-id intent]}]
  (let [request (:intent/request intent)]
    {:proof/receipt-id #uuid "00000000-0000-0000-0000-000000000333"
     :proof/run-id run-id :proof/control-id (:control-id request)
     :proof/policy-revision (get-in request [:expected :policy-revision])
     :proof/candidate-hash (get-in request [:expected :candidate-hash])
     :proof/decision (get-in request [:payload :decision])
     :proof/sha256 (apply str (repeat 64 "e"))}))

(defn- ^{:stratum 0} authorizer [policy]
  (reify identity/Authorizer
    (authorize [_ acting action resource]
      (assoc (identity/authorize f/adapter acting action resource) :decision/policy-revision @policy))))

(defn- ^{:stratum 0} code [answer]
  (get-in answer [:anomaly/data :job-service/error]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} approve [{:keys [revision policy-revision domain]}]
  {:api-version "1.0" :control-id control-id :kind :acceptance-decision :payload {:decision :approve}
   :expected {:job-revision revision :policy-revision policy-revision :candidate-hash (:candidate-hash domain)}})

(deftest ^{:stratum 1} test-acceptance-classifies-unavailable-and-absent-store-reads
  (let [svc (service/service (f/ports {}))
        reconcile! #(service/reconcile-acceptance! svc [] (random-uuid) (random-uuid))]
    (is (= :not-found (code (reconcile!))))
    (with-redefs [store/read-run (constantly f/down)]
      (is (= :not-write-ready (code (reconcile!)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-receipt-lookup-uncertainty-prevents-another-effect
  (let [ledger (store/memory-store)
        applications (atom 0)
        svc (service/service (f/ports {:store ledger :authorizer f/allowing
                                       :confirm-control-target! (constantly true)
                                       :read-acceptance-proof! (constantly nil)
                                       :apply-acceptance! (fn [_] (swap! applications inc))}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "lookup-outage" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (f/walked ledger run-id 0 4)
    (let [request (contract/write-value contract/ControlRequest (approve (service/inspect svc owner run-id)))]
      (is (= :queued (:state (service/queue-control! svc owner run-id request)))))
    (doseq [read-proof! [(constantly f/down) (fn [_] (f/throwing))]]
      (let [outage (assoc svc :read-acceptance-proof! read-proof!)]
        (is (anomaly/anomaly? (service/reconcile-acceptance! outage scope run-id control-id)))
        (is (= :queued (:state (service/inspect-control outage owner run-id control-id))))
        (is (= :validated (get-in (service/inspect outage owner run-id) [:domain :state])))))
    (is (zero? @applications))))

(deftest ^{:stratum 2} test-acceptance-resumes-from-the-applications-exact-receipt
  (let [ledger (store/memory-store)
        policy (atom "r1")
        stored-proof (atom nil)
        application-calls (atom [])
        current? (atom true)
        apply-effect (fn [binding]
                       (swap! application-calls conj binding)
                       (reset! stored-proof (proof-for binding))
                       (throw (ex-info "Fixture lost provider response" {})))
        svc (service/service (f/ports {:store ledger :authorizer (authorizer policy)
                                       :confirm-control-target! (fn [_ _ _] @current?)
                                       :read-acceptance-proof! (fn [_] @stored-proof)
                                       :apply-acceptance! apply-effect}))
        owner (f/as "dave")
        run-id (get-in (service/submit! svc owner "acceptance" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        read-job #(service/inspect svc owner run-id)
        reconcile! #(service/reconcile-acceptance! svc scope run-id control-id)]
    (f/walked ledger run-id 0 4)
    (let [request (contract/write-value contract/ControlRequest (approve (read-job)))]
      (is (= :not-found (code (service/queue-control! svc (f/as "alice") run-id request))))
      (is (= :not-found (code (service/queue-control! svc (f/as "erin") run-id request))))
      (is (= :queued (:state (service/queue-control! svc owner run-id request)))))
    (testing "the scope, policy and target are checked before the application is called"
      (is (= :not-found (code (service/reconcile-acceptance! svc [(str (random-uuid))] run-id control-id))))
      (let [revoked (assoc svc :authorizer (f/denying :run/accept))]
        (is (anomaly/anomaly? (service/reconcile-acceptance! revoked scope run-id control-id)))
        (is (= :queued (:state (service/inspect-control revoked owner run-id control-id))))
        (is (= :validated (get-in (service/inspect revoked owner run-id) [:domain :state])))
        (is (empty? @application-calls)))
      (reset! policy "r2")
      (is (= :stale (code (reconcile!))))
      (reset! policy "r1")
      (reset! current? false)
      (is (= :stale (code (reconcile!))))
      (is (empty? @application-calls)))
    (testing "a lost provider reply can be reconciled after a write outage and policy change"
      (reset! current? true)
      (is (anomaly/anomaly? (reconcile!)))
      (is (= :validated (get-in (read-job) [:domain :state])))
      (let [stopped (assoc svc :store-write-ready? (constantly false))]
        (is (= :not-write-ready (code (service/reconcile-acceptance! stopped scope run-id control-id))))
        (is (= :queued (:state (service/inspect-control stopped owner run-id control-id)))))
      (reset! policy "r2")
      (is (= :applied (:state (reconcile!))))
      (is (= :accepted (get-in (read-job) [:domain :state])))
      (is (= :verified (:state (reconcile!))))
      (is (= :verified (:state (reconcile!))))
      (is (= 1 (count @application-calls))))))

(deftest ^{:stratum 2} test-provider-receipt-survives-a-refused-ledger-append
  (let [ledger (store/memory-store)
        receipt (atom nil)
        applications (atom 0)
        apply! (fn [binding]
                 (swap! applications inc)
                 (reset! receipt (proof-for binding)))
        ports (f/ports {:store ledger :authorizer (authorizer (atom "r1"))
                        :confirm-control-target! (constantly true)
                        :read-acceptance-proof! (fn [_] @receipt) :apply-acceptance! apply!})
        svc (service/service ports)
        owner (f/as "dave")
        run-id (get-in (service/submit! svc owner "append-outage" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (f/walked ledger run-id 0 4)
    (let [request (contract/write-value contract/ControlRequest (approve (service/inspect svc owner run-id)))]
      (is (= :queued (:state (service/queue-control! svc owner run-id request)))))
    (let [fenced (assoc svc :write-fence! (fn [_ refused] refused))]
      (is (= :not-write-ready (code (service/reconcile-acceptance! fenced scope run-id control-id))))
      (is (zero? @applications)))
    (with-redefs [store/append-event! (constantly f/down)]
      (is (= :not-write-ready (code (service/reconcile-acceptance! svc scope run-id control-id)))))
    (is (some? @receipt))
    (is (= :validated (get-in (service/inspect svc owner run-id) [:domain :state])))
    (is (= :queued (:state (service/inspect-control svc owner run-id control-id))))
    (let [reopened (service/service ports)
          fenced (assoc reopened :write-fence! (fn [_ refused] refused))]
      (is (= :not-write-ready (code (service/reconcile-acceptance! fenced scope run-id control-id))))
      (is (= :applied (:state (service/reconcile-acceptance! reopened scope run-id control-id))))
      (is (= :not-write-ready (code (service/reconcile-acceptance! fenced scope run-id control-id))))
      (is (= :verified (:state (service/reconcile-acceptance! reopened scope run-id control-id)))))
    (is (= 1 @applications))))

(comment
  (test-acceptance-resumes-from-the-applications-exact-receipt))
