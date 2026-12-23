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
(ns ai.miniforge.job-service.provider-control-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} provider-callbacks-must-be-configured-as-a-pair
  (let [callbacks {:read-control-proof! (constantly nil) :apply-provider-control! (constantly nil)}]
    (doseq [key (keys callbacks)]
      (is (= :anomalies.job-service/invalid-ports
             (anomaly/subtype (service/service (f/ports (select-keys callbacks [key])))))))
    (is (not (anomaly/anomaly? (service/service (f/ports callbacks)))))
    (is (not (anomaly/anomaly? (service/service (f/ports {})))))
    (is (= :anomalies.job-service/invalid-ports
           (anomaly/subtype (service/service (f/ports {:provider-control-kinds #{:cancel}})))))
    (is (= :anomalies.job-service/invalid-ports
           (anomaly/subtype (service/service (f/ports (assoc callbacks :provider-control-kinds #{:acceptance-decision}))))))))

(deftest ^{:stratum 0} accepted-provider-effects-can-be-reconciled-after-lost-replies
  (doseq [kind [:input :cancel :approval-decision]]
    (let [ledger (store/memory-store)
          saved (atom nil)
          calls (atom [])
          current? (atom true)
          read-proof (fn [_] @saved)
          apply-effect (fn [binding]
                         (swap! calls conj binding)
                         (reset! saved (f/provider-proof binding))
                         (throw (ex-info "Fixture lost the effect reply" {})))
          ports (f/ports {:store ledger :authorizer f/allowing
                          :confirm-control-target! (fn [& _] @current?)
                          :read-control-proof! read-proof :apply-provider-control! apply-effect})
          svc (service/service ports)
          owner (f/as "alice")
          run-id (get-in (service/submit! svc owner "provider-control" (f/body "fixture")) [:job-service/job :run-id])
          control-id (random-uuid)
          scope (:job-store/scope (store/read-run ledger run-id))
          reconcile! #(service/reconcile-provider-control! % scope run-id control-id)]
      (f/walked ledger run-id 0 1)
      (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request kind control-id)))))
      (is (= :not-found (f/error-code (service/reconcile-provider-control! svc (pop scope) run-id control-id))))
      (is (= :not-write-ready (f/error-code (reconcile! (assoc svc :write-fence! (fn [_ refused] refused))))))
      (reset! current? false)
      (is (= :stale (f/error-code (reconcile! svc))))
      (is (empty? @calls))
      (reset! current? true)
      (is (anomaly/anomaly? (reconcile! svc)))
      (is (= :queued (:state (service/inspect-control svc owner run-id control-id))))
      (is (= [scope run-id 1] ((juxt :control/scope :control/run-id :control/attempt) (first @calls))))
      (let [reopened (service/service ports)]
        (is (= :applied (:state (reconcile! reopened))))
        (is (= (if (= kind :cancel) :cancelled :running)
               (get-in (service/inspect reopened owner run-id) [:execution :state])))
        (is (= :verified (:state (reconcile! reopened)))))
      (is (= 1 (count @calls))))))

(deftest ^{:stratum 0} cancel-cleanup-and-proof-can-recover-after-terminal-execution
  (let [ledger (store/memory-store)
        retained (atom nil)
        cleanup-ready? (atom false)
        published (atom nil)
        calls (atom 0)
        svc (service/service
             (f/ports {:store ledger :authorizer f/allowing :confirm-control-target! (constantly true)
                       :read-control-proof! (fn [_]
                                              (or @published (when-let [proof @retained]
                                                               (if @cleanup-ready? (reset! published proof) f/down))))
                       :apply-provider-control! (fn [binding]
                                                  (swap! calls inc)
                                                  (reset! retained (f/provider-proof binding))
                                                  f/down)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "cancel-proof-recovery" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        control-id (random-uuid)
        reconcile! #(service/reconcile-provider-control! svc scope run-id control-id)]
    (f/walked ledger run-id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request :cancel control-id)))))
    (is (anomaly/anomaly? (reconcile!)))
    (is (nil? @published))
    (is (= :queued (:state (service/inspect-control svc owner run-id control-id))))
    (is (= 3 (get-in (store/append-event! ledger run-id 2 (nth f/walk 2)) [:job-store/run :run/revision])))
    (is (anomaly/anomaly? (reconcile!)))
    (reset! cleanup-ready? true)
    (is (= :not-write-ready
           (f/error-code (service/reconcile-provider-control! (assoc svc :write-fence! (fn [_ refused] refused))
                                                              scope run-id control-id))))
    (is (nil? @published))
    (is (= :applied (:state (reconcile!))))
    (is (= :verified (:state (reconcile!))))
    (is (= @retained @published))
    (is (= :completed (get-in (service/inspect svc owner run-id) [:execution :state])))
    (is (= 1 @calls))))

(deftest ^{:stratum 0} provider-supervisors-can-classify-missing-and-unavailable-runs
  (let [svc (service/service (f/ports {}))
        reconcile! #(service/reconcile-provider-control! svc [] (random-uuid) (random-uuid))]
    (is (= :not-found (f/error-code (reconcile!))))
    (with-redefs [store/read-run (constantly f/down)]
      (is (= :not-write-ready (f/error-code (reconcile!)))))))

(deftest ^{:stratum 0} input-requires-a-claimed-provider-attempt
  (let [ledger (store/memory-store)
        calls (atom [])
        svc (service/service
             (f/ports {:store ledger :authorizer f/allowing :confirm-control-target! (constantly true)
                       :read-control-proof! (constantly nil)
                       :apply-provider-control! (fn [binding] (swap! calls conj binding) (f/provider-proof binding))}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "input" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        control-id (random-uuid)]
    (is (= :stale (f/error-code (service/queue-control! svc owner run-id (f/provider-control-request :input control-id 0)))))
    (is (empty? (:job-store/events (store/run-history ledger run-id))))
    (f/walked ledger run-id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request :input control-id)))))
    (is (= :applied (:state (service/reconcile-provider-control! svc scope run-id control-id))))
    (let [completion (store/append-event! ledger run-id 3 (nth f/walk 2))
          revision (get-in completion [:job-store/run :run/revision])]
      (is (= 4 revision))
      (is (= :stale (f/error-code (service/queue-control! svc owner run-id (f/provider-control-request :input (random-uuid) revision)))))
      (is (= [:running :queued :applied :completed]
             (mapv :event/to (:job-store/events (store/run-history ledger run-id))))))
    (is (= [1] (mapv :control/attempt @calls)))))

(deftest ^{:stratum 0} later-queue-entries-do-not-stale-an-unchanged-target
  (let [ledger (store/memory-store)
        calls (atom [])
        apply! (fn [binding] (swap! calls conj binding) (f/provider-proof binding))
        svc (service/service (f/ports {:store ledger :authorizer f/allowing
                                       :confirm-control-target! (constantly true)
                                       :read-control-proof! (constantly nil) :apply-provider-control! apply!}))
        owner (f/as "alice")
        id (get-in (service/submit! svc owner "inputs" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger id))
        first-id (random-uuid)
        second-id (random-uuid)]
    (f/walked ledger id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner id (f/provider-control-request :input first-id 1)))))
    (is (= :queued (:state (service/queue-control! svc owner id (f/provider-control-request :input second-id 2)))))
    (is (= :applied (:state (service/reconcile-provider-control! svc scope id first-id))))
    (is (= 3 (:control/observed-job-revision (first @calls))))
    (is (= :stale (f/error-code (service/reconcile-provider-control! svc scope id second-id))))
    (is (= 1 (count @calls)))))

(deftest ^{:stratum 0} explicit-provider-kinds-preserve-legacy-queue-semantics
  (let [ledger (store/memory-store)
        svc (service/service (f/ports {:store ledger :authorizer f/allowing :confirm-control-target! (constantly true)
                                       :provider-control-kinds #{:cancel}
                                       :read-control-proof! (constantly nil) :apply-provider-control! f/provider-proof}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "selected-kinds" (f/body "fixture")) [:job-service/job :run-id])
        input-id (random-uuid) cancel-id (random-uuid)]
    (f/walked ledger run-id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request :input input-id)))))
    (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request :cancel cancel-id 2)))))
    (let [controls (get-in (store/read-run ledger run-id) [:job-store/run :run/controls])]
      (is (not (contains? (get controls input-id) :provider-attempt)))
      (is (= 1 (get-in controls [cancel-id :provider-attempt]))))))

(deftest ^{:stratum 0} confirmed-non-dispatch-refuses-only-a-terminal-cancellation
  (doseq [terminal? [false true]]
    (let [ledger (store/memory-store) proof (atom nil) effects (atom [])
          absent (anomaly/sub-anomaly :not-found :anomalies.job-control/not-dispatched "fixture" {})
          svc (service/service (f/ports {:store ledger :authorizer f/allowing :confirm-control-target! (constantly true)
                                         :read-control-proof! (fn [_] (or @proof absent))
                                         :apply-provider-control! (fn [binding]
                                                                    (swap! effects conj binding)
                                                                    (reset! proof (f/provider-proof binding)))}))
          owner (f/as "alice")
          run-id (get-in (service/submit! svc owner "confirmed-non-dispatch" (f/body "fixture")) [:job-service/job :run-id])
          scope (:job-store/scope (store/read-run ledger run-id)) id (random-uuid)
          reconcile! #(service/reconcile-provider-control! svc scope run-id id)]
      (f/walked ledger run-id 0 1)
      (is (= :queued (:state (service/queue-control! svc owner run-id (f/provider-control-request :cancel id)))))
      (when terminal? (store/append-event! ledger run-id 2 (nth f/walk 2)))
      (is (= (if terminal? :refused :applied) (:state (reconcile!))))
      (is (= (if terminal? 0 1) (count @effects)))
      (is (= (if terminal? :completed :cancelled) (get-in (service/inspect svc owner run-id) [:execution :state]))))))

(comment
  (accepted-provider-effects-can-be-reconciled-after-lost-replies))
