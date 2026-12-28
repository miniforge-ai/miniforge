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
(ns ai.miniforge.job-service.hosted-cancellation-recovery-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service-http.composition :as composition]
   [ai.miniforge.job-service-http.listener :as listener]
   [ai.miniforge.job-service.http-fixture :as fixture]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-service.interface.hosted-cancellation :as hosted]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} wait-ms 5000)

(defn- ^{:stratum 0} owner []
  (let [principal (some (fn [{:member/keys [principal]}]
                          (when (= "alice" (:principal/display-name principal)) (:principal/id principal)))
                        (vals (:directory/members caller/conformance-scenario)))]
    {:material/caller-id "app-a" :material/principal-id principal}))

(defn- ^{:stratum 0} no-stop [& _]
  (throw (AssertionError. "An unavailable placement cannot receive a stop")))

(defn- ^{:stratum 0} queued! [svc store owner key running?]
  (let [run-id (get-in (service/submit! svc owner key (fixture/submit-body key)) [:job-service/job :run-id])
        control-id (random-uuid)
        revision (if running? 1 0)]
    (when running?
      (is (= revision (get-in (store/append-event! store run-id 0 {:event/dimension :execution :event/to :running :event/at (Instant/now)})
                              [:job-store/run :run/revision]))))
    (is (= :queued (:state (service/queue-control! svc owner run-id
                                                   (contract/write-value contract/ControlRequest
                                                                         {:api-version "1.0" :control-id control-id :kind :cancel
                                                                          :payload {} :expected {:job-revision revision}})))))
    {:scope (:job-store/scope (store/read-run store run-id)) :run-id run-id :control-id control-id}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} options [ledger candidates cursor reports]
  (let [authority (caller/reference-adapter caller/conformance-scenario)
        gate (Object.)]
    {:ledger ledger
     :service-ports {:authenticator authority :authorizer authority :workflows [fixture/workflow]
                     :store-write-ready? (constantly true) :ownership-ready? (constantly true)
                     :confirm-control-target! (constantly true)
                     :write-fence! (fn [commit! _] (locking gate (commit!)))}
     :runner-factory (fn [_] (reify runner/JobRunner
                               (start! [_ launch] {:job-runner/run-id (:launch/run-id launch)})
                               (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})))
     :recovery {:interval-ms 10 :page-size 2 :shutdown-wait-ms wait-ms
                :authorize! (constantly false)
                :read-page! (fn [position _]
                              (when position (deliver cursor position))
                              (let [page (if position [] @candidates)]
                                {:candidates page :next-cursor (when (seq page) "next")}))
                :report! #(swap! reports conj %)}}))

(defn- ^{:stratum 1} cancellation-ports [{:keys [with-current-placement!]}]
  {:read-control-proof! (constantly nil)
   :apply-provider-control! #(with-current-placement! % no-stop)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} unavailable-attachment-does-not-hold-the-http-recovery-page
  (let [ledger (ledger/memory-ledger) store (store/ledger-backed-store ledger)
        actor (owner) candidates (atom []) cursor (promise) reports (atom []) captured (promise)
        opts (hosted/attach (options ledger candidates cursor reports)
                            {:authority {:supervised-placement! (constantly {:placement/absent? true})}
                             :cancellation-ports! cancellation-ports})]
    (with-redefs [listener/start! (fn [svc _] (deliver captured svc) {:stop! (constantly true)})]
      (let [running (composition/start! opts) svc (deref captured wait-ms nil)]
        (try
          (let [missing (queued! svc store actor "missing-placement" true)
                available (queued! svc store actor "prestart-cancel" false)]
            (reset! candidates [missing available])
            (is (= "next" (deref cursor wait-ms nil)))
            (is (= :anomalies.job-service/hosted-placement-unavailable
                   (anomaly/subtype (:recovery/result (first @reports)))))
            (is (= :applied (:state (:recovery/result (second @reports)))))
            (is (= :queued (:state (service/inspect-control svc actor (:run-id missing) (:control-id missing))))))
          (finally ((:stop! running))))))))
