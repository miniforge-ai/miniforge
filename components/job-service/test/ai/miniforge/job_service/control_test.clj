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
(ns ai.miniforge.job-service.control-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} control-id #uuid "00000000-0000-0000-0000-000000000111")

(defn- ^{:stratum 0} queue! [svc actor run-id request]
  (service/queue-control! svc (f/as actor) run-id (contract/write-value contract/ControlRequest request)))

(defn- ^{:stratum 0} code [answer]
  (get-in answer [:anomaly/data :job-service/error]))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} cancellation
  {:api-version "1.0" :control-id control-id :kind :cancel :expected {:job-revision 0}
   :payload {:reason "fixture"}})

(deftest ^{:stratum 1} test-queued-acceptance-requires-a-receipt
  (let [ledger (store/memory-store)
        svc (service/service (f/ports {:store ledger :authorizer f/allowing
                                       :confirm-control-target! (constantly true)}))
        run-id (get-in (service/submit! svc (f/as "alice") "accept" (f/body "fixture")) [:job-service/job :run-id])
        candidate-hash (:event/candidate-hash (second f/walk))
        request {:api-version "1.0" :control-id control-id :kind :acceptance-decision
                 :expected {:job-revision 4 :candidate-hash candidate-hash :policy-revision "r1"}
                 :payload {:decision :approve}}
        event {:event/dimension :control :event/to :applied :event/control-id control-id :event/at f/t0}
        proof {:proof/run-id run-id :proof/control-id control-id :proof/receipt-id (random-uuid)
               :proof/sha256 (apply str (repeat 64 "d")) :proof/candidate-hash candidate-hash
               :proof/policy-revision "r1" :proof/decision :approve}]
    (f/walked ledger run-id 0 4)
    (is (= :queued (:state (queue! svc "alice" run-id request))))
    (is (= :receipt-v1 (get-in (store/read-run ledger run-id)
                               [:job-store/run :run/controls control-id :acceptance-protocol])))
    (is (= :anomalies.job-run/invalid-acceptance-proof
           (anomaly/subtype (store/append-event! ledger run-id 5 event))))
    (is (= :accepted (get-in (store/append-event! ledger run-id 5 (assoc event :event/acceptance-proof proof))
                             [:job-store/run :run/dimensions :domain :state])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-controls-need-current-authority-before-queuing
  (let [ledger (store/memory-store)
        targets (atom [])
        current? (atom false)
        svc (service/service (f/ports {:store ledger :confirm-control-target!
                                       (fn [_ job request]
                                         (swap! targets conj [(:revision job) (:kind request)])
                                         @current?)}))
        run-id (get-in (service/submit! svc (f/as "alice") "key" (f/body "fixture")) [:job-service/job :run-id])]
    (testing "inaccessible and unknown runs are indistinguishable"
      (is (= (repeat 3 :not-found)
             (map code [(queue! svc "bob" run-id cancellation)
                        (queue! svc "erin" run-id cancellation)
                        (queue! svc "alice" (random-uuid) cancellation)])))
      (is (empty? @targets)))
    (testing "stale job and target bindings leave no event"
      (is (= :stale (code (queue! svc "alice" run-id (assoc cancellation :expected {:job-revision 5})))))
      (is (empty? @targets))
      (is (= :stale (code (queue! svc "alice" run-id cancellation))))
      (is (= [] (:job-store/events (store/run-history ledger run-id)))))
    (testing "accepted intent is queued once without asserting an effect"
      (reset! current? true)
      (let [queued (queue! svc "alice" run-id cancellation)
            saved (store/read-run ledger run-id)]
        (is (= :queued (:state queued)))
        (is (= queued (service/inspect-control svc (f/as "alice") run-id control-id)))
        (is (= :not-found (code (service/inspect-control svc (f/as "bob") run-id control-id))))
        (is (= queued (queue! svc "alice" run-id cancellation)))
        (is (= :key-conflict (code (queue! svc "alice" run-id (assoc cancellation :payload {})))))
        (is (= cancellation (get-in saved [:job-store/run :run/controls control-id :intent :intent/request])))
        (is (= :admitted (get-in saved [:job-store/run :run/dimensions :execution :state])))
        (is (= [[0 :cancel] [0 :cancel]] @targets))))))

(deftest ^{:stratum 2} test-prestart-cancel-rechecks-current-authority-and-verifies-separately
  (let [ledger (store/memory-store)
        launch (atom nil)
        checked (atom 0)
        confirm! (fn [_ _ _] (swap! checked inc) true)
        svc (service/service
             (f/ports {:store ledger :confirm-control-target! confirm!
                       :runner (f/recording-runner (fn [request] (reset! launch request)
                                                     {:job-runner/run-id (:launch/run-id request)}))}))
        run-id (get-in (service/submit! svc (f/as "alice") "key" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (is (= :not-found (code (service/reconcile-prestart-cancel! svc ["other-tenant"] run-id control-id))))
    (is (= :forbidden
           (code (service/reconcile-prestart-cancel! (assoc svc :authorizer (f/denying :run/control))
                                                     scope run-id control-id))))
    (is (= 1 @checked))
    (is (= :applied (:state (service/reconcile-prestart-cancel! svc scope run-id control-id))))
    (is (= 2 @checked))
    (is (= :anomalies.job-run/transition-refused
           (anomaly/subtype ((:launch/claim! @launch)))))
    (is (= {:state :cancelled :attempt 0} (:execution (service/inspect svc (f/as "alice") run-id))))
    (let [before (store/run-history ledger run-id)]
      (doseq [[history expected] [[f/down :not-write-ready] [{:job-store/events []} :stale]]]
        (with-redefs [store/run-history (constantly history)]
          (is (= expected (code (service/reconcile-prestart-cancel! svc scope run-id control-id)))))
        (is (= before (store/run-history ledger run-id)))))
    (let [verified (service/reconcile-prestart-cancel! svc scope run-id control-id)]
      (is (= :verified (:state verified)))
      (is (= verified (service/reconcile-prestart-cancel! svc scope run-id control-id))))))

(deftest ^{:stratum 2} test-prestart-cancel-classifies-store-read-and-append-refusals
  (let [ledger (store/memory-store)
        svc (service/service (f/ports {:store ledger :confirm-control-target! (constantly true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "cancel-refusals" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        advance! #(service/reconcile-prestart-cancel! svc scope run-id control-id)
        stale (anomaly/sub-anomaly :conflict :anomalies.job-store/stale-revision "stale fixture" {})]
    (is (= :not-found (code (service/reconcile-prestart-cancel! svc scope (random-uuid) control-id))))
    (with-redefs [store/read-run (constantly f/down)]
      (is (= :not-write-ready (code (advance!)))))
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (doseq [[stored-state next-state] [[:queued :applied] [:applied :verified]]]
      (let [before (store/run-history ledger run-id)]
        (doseq [[failure expected] [[f/down :not-write-ready] [stale :stale]]]
          (with-redefs [store/append-event! (constantly failure)]
            (is (= expected (code (advance!)))))
          (is (= stored-state (:state (service/inspect-control svc owner run-id control-id))))
          (is (= before (store/run-history ledger run-id))))
        (is (= next-state (:state (advance!))))))))

(deftest ^{:stratum 2} test-prestart-cancel-refuses-stale-bindings-before-applying
  (let [ledger (store/memory-store)
        revised (reify identity/Authorizer
                  (authorize [_ acting action resource]
                    (assoc (identity/authorize f/adapter acting action resource) :decision/policy-revision "new")))
        target? (atom true)
        checked (atom 0)
        svc (service/service (f/ports {:store ledger
                                       :confirm-control-target! (fn [& _] (swap! checked inc) @target?)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "stale" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (let [history (store/run-history ledger run-id)]
      (is (= :stale (code (service/reconcile-prestart-cancel! (assoc svc :authorizer revised) scope run-id control-id))))
      (is (= 1 @checked))
      (reset! target? false)
      (is (= :stale (code (service/reconcile-prestart-cancel! svc scope run-id control-id))))
      (is (= 2 @checked))
      (is (= history (store/run-history ledger run-id))))
    (reset! target? true)
    (store/append-event! ledger run-id 1 {:event/dimension :environment :event/to :acquiring :event/at f/t0})
    (let [history (store/run-history ledger run-id)]
      (is (= :stale (code (service/reconcile-prestart-cancel! svc scope run-id control-id))))
      (is (= 2 @checked))
      (is (= history (store/run-history ledger run-id)))
      (is (= :queued (:state (service/inspect-control svc owner run-id control-id)))))))

(deftest ^{:stratum 2} test-queued-input-does-not-invalidate-a-worker-claim
  (let [ledger (store/memory-store)
        launch (atom nil)
        runner (f/recording-runner (fn [request]
                                     (reset! launch request)
                                     {:job-runner/run-id (:launch/run-id request)}))
        svc (service/service (f/ports {:store ledger :runner runner
                                       :confirm-control-target! (constantly true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "queued-input" (f/body "fixture")) [:job-service/job :run-id])
        request (assoc cancellation :kind :input :payload {:value 2})]
    (is (= :queued (:state (queue! svc "alice" run-id request))))
    (is (= :queued (:state (queue! svc "alice" run-id (assoc request :payload {:value 2.0M})))))
    (is (true? ((:launch/claim! @launch))))
    (is (= [:queued :running] (mapv :event/to (:job-store/events (store/run-history ledger run-id)))))
    (is (= :anomalies.job-store/stale-revision (anomaly/subtype ((:launch/claim! @launch)))))))

(deftest ^{:stratum 2} test-overlapping-control-retries-return-the-winning-intent
  (let [ledger (store/memory-store)
        first? (atom true)
        retry! (atom nil)
        winner (promise)
        svc (service/service (f/ports {:store ledger
                                       :confirm-control-target!
                                       (fn [_ _ _]
                                         (when (compare-and-set! first? true false)
                                           (deliver winner (@retry!)))
                                         true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "overlap" (f/body "fixture")) [:job-service/job :run-id])]
    (reset! retry! #(queue! svc "alice" run-id cancellation))
    (let [answer (@retry!)]
      (is (= :queued (:state answer)))
      (is (= answer (deref winner 1000 nil)))
      (is (= 1 (count (:job-store/events (store/run-history ledger run-id))))))))

(deftest ^{:stratum 2} test-cancel-apply-and-verification-wait-for-confirmed-write-readiness
  (let [ledger (store/memory-store)
        svc (service/service (f/ports {:store ledger :confirm-control-target! (constantly true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "when-ready" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (doseq [[before after] [[:queued :applied] [:applied :verified]]]
      (let [history (store/run-history ledger run-id)]
        (doseq [probe [:store-write-ready? :ownership-ready?] unconfirmed [false :unknown]]
          (let [degraded (assoc svc probe (constantly unconfirmed))]
            (is (= :not-write-ready (code (service/reconcile-prestart-cancel! degraded scope run-id control-id))))
            (is (= before (:state (service/inspect-control degraded owner run-id control-id))))
            (is (= history (store/run-history ledger run-id)))))
        (let [fenced (assoc svc :write-fence! (fn [_ refused] refused))]
          (is (= :not-write-ready (code (service/reconcile-prestart-cancel! fenced scope run-id control-id))))
          (is (= history (store/run-history ledger run-id)))))
      (is (= after (:state (service/reconcile-prestart-cancel! svc scope run-id control-id)))))))

(deftest ^{:stratum 2} test-prestart-cancellation-remains-writable-during-runner-outage
  (let [ledger (store/memory-store)
        available? (atom true)
        adapter (reify runner/JobRunner
                  (start! [_ launch] {:job-runner/run-id (:launch/run-id launch)})
                  (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})
                  runner/WriteReadiness
                  (write-ready? [_] @available?))
        svc (service/service (f/ports {:store ledger :runner adapter :confirm-control-target! (constantly true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "runner-outage" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))]
    (reset! available? false)
    (is (= {:readiness/write? false} (service/readiness svc)))
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (is (= :applied (:state (service/reconcile-prestart-cancel! svc scope run-id control-id))))
    (is (= :verified (:state (service/reconcile-prestart-cancel! svc scope run-id control-id))))
    (is (= :cancelled (get-in (service/inspect svc owner run-id) [:execution :state])))))

(deftest ^{:stratum 2} test-claim-rechecks-ownership-after-a-stale-control-write
  (let [ledger (store/memory-store)
        launch (atom nil)
        owned? (atom true)
        runner (f/recording-runner (fn [request]
                                     (reset! launch request)
                                     {:job-runner/run-id (:launch/run-id request)}))
        svc (service/service (f/ports {:store ledger :runner runner :ownership-ready? #(deref owned?)
                                       :confirm-control-target! (constantly true)}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "claim-fence" (f/body "fixture")) [:job-service/job :run-id])
        history store/run-history]
    (is (= :queued (:state (queue! svc "alice" run-id cancellation))))
    (with-redefs [store/run-history (fn [& args]
                                      (reset! owned? false)
                                      (apply history args))]
      (is (= :anomalies.job-service/not-write-ready (anomaly/subtype ((:launch/claim! @launch))))))
    (is (= [:queued] (mapv :event/to (:job-store/events (history ledger run-id)))))))

(deftest ^{:stratum 2} test-a-recheck-refused-after-a-stale-write-is-the-answer
  (let [ledger (store/memory-store)
        authorizer (atom f/allowing)
        rechecked (reify identity/Authorizer
                    (authorize [_ acting action resource]
                      (identity/authorize @authorizer acting action resource)))
        stale (anomaly/sub-anomaly :conflict :anomalies.job-store/stale-revision "stale fixture" {})
        svc (service/service (f/ports {:store ledger :authorizer rechecked :confirm-control-target! (constantly true)}))
        run-id (get-in (service/submit! svc (f/as "alice") "recheck" (f/body "fixture")) [:job-service/job :run-id])]
    (with-redefs [store/append-event! (fn [& _]
                                        (reset! authorizer (f/denying :run/control))
                                        stale)]
      (is (= :not-found (code (queue! svc "alice" run-id cancellation)))))))

(deftest ^{:stratum 2} test-decision-controls-require-their-own-action
  (doseq [[kind action binding] [[:approval-decision :run/approve {:approval-id (random-uuid)}]
                                 [:acceptance-decision :run/accept {:candidate-hash (apply str (repeat 64 "a"))}]]]
    (let [ledger (store/memory-store)
          targets (atom [])
          denied (reify identity/Authorizer
                   (authorize [_ acting asked resource]
                     (cond-> (identity/authorize f/allowing acting asked resource)
                       (= action asked) (assoc :decision/allowed? false :decision/reason :denied/not-granted))))
          svc (service/service (f/ports {:store ledger :authorizer f/allowing
                                         :confirm-control-target! (fn [_ _ request] (swap! targets conj request) true)}))
          run-id (get-in (service/submit! svc (f/as "alice") "decision" (f/body "fixture")) [:job-service/job :run-id])
          request (assoc cancellation :kind kind :payload {:decision :approve}
                         :expected (assoc binding :job-revision 4 :policy-revision "r1"))]
      (f/walked ledger run-id 0 4)
      (let [before (store/run-history ledger run-id)]
        (is (= :not-found (code (queue! (assoc svc :authorizer denied) "alice" run-id request))))
        (is (= before (store/run-history ledger run-id)))
        (is (empty? @targets)))
      (is (= :queued (:state (queue! svc "alice" run-id request))))
      (is (= [request] @targets)))))

(deftest ^{:stratum 2} test-a-control-rechecks-readiness-after-target-confirmation
  (doseq [probe [:store-write-ready? :ownership-ready?]]
    (let [ledger (store/memory-store)
          ready? (atom true)
          target! (fn [& _] (reset! ready? false) true)
          svc (service/service (f/ports {:store ledger probe #(deref ready?) :confirm-control-target! target!}))
          run-id (get-in (service/submit! svc (f/as "alice") "current" (f/body "fixture")) [:job-service/job :run-id])]
      (is (= :not-write-ready (code (queue! svc "alice" run-id cancellation))))
      (is (= [] (:job-store/events (store/run-history ledger run-id)))))))

(deftest ^{:stratum 2} test-control-store-read-outage-is-retryable
  (let [svc (service/service (f/ports {}))]
    (with-redefs [store/read-run (constantly f/down)]
      (is (= :not-write-ready (code (queue! svc "alice" (random-uuid) cancellation)))))))

(comment
  (test-controls-need-current-authority-before-queuing))
