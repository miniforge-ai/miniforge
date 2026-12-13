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
(ns ai.miniforge.job-service.provider-qualification-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-service.provider-control-test :as control]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} provider-proof-and-control-history-survive-a-store-outage-and-reopen
  (let [root (Files/createTempDirectory "provider-control-ledger" (make-array FileAttribute 0))
        history-path (str (.resolve root "history"))
        receipt-file (io/file (str (.resolve root "receipt.edn")))
        open-store #(store/ledger-backed-store (ledger/file-ledger history-path))
        history (open-store)
        ports {:authorizer f/allowing
               :confirm-control-target! (constantly true)
               :read-control-proof! (fn [_]
                                      (when (.isFile receipt-file) (edn/read-string (slurp receipt-file))))
               :apply-provider-control! (fn [binding]
                                          (when (.exists receipt-file)
                                            (throw (AssertionError. "Duplicate effect before reopening")))
                                          (let [receipt (#'control/proof binding)]
                                            (spit receipt-file (pr-str receipt))
                                            receipt))}
        svc (service/service (f/ports (assoc ports :store history)))
        owner (f/as "alice")]
    (try
      (let [run-id (get-in (service/submit! svc owner "restart" (f/body "fixture")) [:job-service/job :run-id])
            control-id (random-uuid)
            scope (:job-store/scope (store/read-run history run-id))
            reconcile! #(service/reconcile-provider-control! % scope run-id control-id)]
        (f/walked history run-id 0 1)
        (is (= :queued (:state (service/queue-control! svc owner run-id (#'control/request :input control-id)))))
        (with-redefs [store/append-event! (constantly f/down)]
          (is (= :not-write-ready (#'control/code (reconcile! svc)))))
        (let [replacement (open-store)
              reopened (service/service
                        (f/ports (assoc ports :store replacement
                                              :apply-provider-control! (fn [_] (throw (AssertionError. "Duplicate effect"))))))
              event-order #(mapv :event/to (:job-store/events (store/run-history replacement run-id)))]
          (is (= [:running :queued] (event-order)))
          (is (= :queued (:state (service/inspect-control reopened owner run-id control-id))))
          (is (= :applied (:state (reconcile! reopened))))
          (is (= [:running :queued :applied] (event-order)))
          (is (= :verified (:state (reconcile! reopened))))
          (is (= [:running :queued :applied :verified] (event-order)))))
      (finally
        (doseq [file (reverse (file-seq (io/file (str root))))]
          (io/delete-file file))))))

(deftest ^{:stratum 0} approvals-require-current-authority-before-the-effect
  (let [history (store/memory-store)
        permission? (atom true)
        policy (atom "r1")
        application (atom nil)
        calls (atom 0)
        authority (reify identity/Authorizer
                    (authorize [_ _ _ _]
                      {:decision/allowed? @permission? :decision/policy-revision @policy
                       :decision/reason (if @permission? :granted/any :denied/revoked)}))
        svc (service/service
             (f/ports {:store history :authorizer authority :confirm-control-target! (constantly true)
                       :read-control-proof! (fn [_] @application)
                       :apply-provider-control! (fn [binding]
                                                  (swap! calls inc)
                                                  (reset! application (#'control/proof binding))
                                                  (throw (ex-info "Fixture lost the approval reply" {})))}))
        owner (f/as "alice")
        id (get-in (service/submit! svc owner "approve" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run history id))
        control-id (random-uuid)
        reconcile! #(service/reconcile-provider-control! svc scope id control-id)]
    (is (= :queued (:state (service/queue-control! svc owner id (#'control/request :approval-decision control-id 0)))))
    (reset! permission? false)
    (is (= :forbidden (#'control/code (reconcile!))))
    (reset! permission? true)
    (reset! policy "r2")
    (is (= :stale (#'control/code (reconcile!))))
    (is (zero? @calls))
    (is (= :queued (:state (service/inspect-control svc owner id control-id))))
    (reset! policy "r1")
    (is (anomaly/anomaly? (reconcile!)))
    (is (= 1 @calls))
    (is (= 1 (get-in (store/append-event! history id 1 (first f/walk)) [:job-store/run :run/attempt])))
    (is (= :applied (:state (reconcile!))))
    (is (= :verified (:state (reconcile!))))
    (is (= 1 @calls))))

(comment
  (provider-proof-and-control-history-survive-a-store-outage-and-reopen))
