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
(ns ai.miniforge.job-service.interface.hosted-cancellation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-service.interface.hosted-cancellation :as hosted]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} attached [scope run-id attempt]
  {:placement/state :pending :placement/attempt attempt
   :placement/acting {:acting/tenant-id (parse-uuid (first scope))
                      :acting/principal-id (parse-uuid (second scope))}
   :placement/request {:environment/run-id run-id}
   :placement/lease :fixture-lease :placement/binding :fixture-binding})

(defn- ^{:stratum 0} on-second-fence [f]
  (let [calls (atom 0)]
    #(when (= 2 (swap! calls inc)) (f))))

(defn- ^{:stratum 0} adapter [proof effects]
  (fn [{:keys [with-current-placement!]}]
    {:read-control-proof! (fn [_] @proof)
     :apply-provider-control! (fn [binding]
                                (with-current-placement! binding
                                  (fn [handoff]
                                    (swap! effects conj [binding handoff])
                                    (reset! proof (f/provider-proof binding)))))}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fixture [overrides]
  (let [ledger (ledger/memory-ledger)
        store (store/ledger-backed-store ledger)
        proof (atom nil) effects (atom []) lookup (atom nil) looked-up (atom [])
        on-fence (atom (constantly nil)) on-probe (atom (constantly nil)) policy (atom "r1")
        acting (f/as "alice")
        ports (f/ports (merge {:store store
                               :authorizer (reify identity/Authorizer
                                             (authorize [_ _ _ _]
                                               {:decision/allowed? true :decision/reason :granted/any
                                                :decision/policy-revision @policy}))
                               :confirm-control-target! (constantly true)
                               :store-write-ready? #(do (@on-probe) true)
                               :write-fence! (fn [commit! _] (@on-fence) (commit!))}
                              overrides))
        opts {:ledger ledger :service-ports ports}
        cancellation {:authority {:supervised-placement! (fn [run-id attempt]
                                                           (swap! looked-up conj [run-id attempt])
                                                           @lookup)}
                      :cancellation-ports! (adapter proof effects)}
        composed (hosted/attach opts cancellation)
        svc (service/service (:service-ports composed))
        run-id (get-in (service/submit! svc acting "fixture" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run store run-id))
        reconcile! (get-in composed [:recovery :reconcile-control!])]
    (f/walked store run-id 0 1)
    (reset! lookup (attached scope run-id 1))
    {:opts opts :cancellation cancellation :svc svc :store store :scope scope :run-id run-id :acting acting
     :effects effects :lookup lookup :looked-up looked-up :on-fence on-fence :on-probe on-probe :policy policy
     :queue! #(service/queue-control! svc acting run-id (f/provider-control-request %1 %2))
     :reconcile! #(reconcile! svc scope run-id %)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} exact-placement-and-current-policy-are-required
  (let [{:keys [scope run-id queue! reconcile! lookup looked-up effects on-fence policy]} (fixture {})
        id (random-uuid) original @lookup]
    (is (= :queued (:state (queue! :cancel id))))
    (reset! lookup {:placement/absent? true})
    (is (= :anomalies.job-service/hosted-placement-unavailable (anomaly/subtype (reconcile! id))))
    (reset! lookup (attached (assoc scope 0 (str (random-uuid))) run-id 1))
    (is (= :anomalies.job-service/hosted-placement-unavailable (anomaly/subtype (reconcile! id))))
    (reset! lookup (assoc original :placement/attempt 2))
    (is (= :anomalies.job-service/hosted-placement-unavailable (anomaly/subtype (reconcile! id))))
    (reset! lookup (assoc original :placement/unresolved #{:lease}))
    (is (= :anomalies.job-service/hosted-placement-unavailable (anomaly/subtype (reconcile! id))))
    (reset! lookup original)
    (reset! on-fence (on-second-fence #(reset! policy "r2")))
    (is (= :stale (f/error-code (reconcile! id))))
    (is (empty? @effects))
    (reset! on-fence (constantly nil))
    (reset! policy "r1")
    (is (= :applied (:state (reconcile! id))))
    (is (= :verified (:state (reconcile! id))))
    (is (= 1 (count @effects)))
    (is (= original (second (first @effects))))
    (is (= #{[run-id 1]} (set @looked-up)))))

(deftest ^{:stratum 2} stale-job-after-claim-fence-does-not-dispatch
  (let [{:keys [store run-id queue! reconcile! effects on-fence]} (fixture {})
        id (random-uuid)]
    (is (= :queued (:state (queue! :cancel id))))
    (reset! on-fence (on-second-fence #(store/append-event! store run-id 2 (nth f/walk 2))))
    (is (= :stale (f/error-code (reconcile! id))))
    (is (empty? @effects))))

(deftest ^{:stratum 2} other-provider-control-is-delegated-or-refused
  (let [effects (atom [])
        proof (atom nil)
        callbacks {:read-control-proof! (fn [_] @proof)
                   :apply-provider-control! (fn [binding]
                                              (swap! effects conj binding)
                                              (reset! proof (f/provider-proof binding)))}
        {:keys [opts cancellation svc queue! run-id scope]} (fixture callbacks)
        id (random-uuid) prior-calls (atom [])
        prior! (fn [service scope run-id control-id]
                 (swap! prior-calls conj [scope run-id control-id])
                 (service/reconcile-provider-control! service scope run-id control-id))
        attached (hosted/attach (assoc opts :recovery {:reconcile-control! prior!}) cancellation)
        other! (get-in attached [:recovery :reconcile-control!])
        without (fixture {})]
    (is (= :unsupported (f/error-code ((:queue! without) :input (random-uuid)))))
    (is (= :queued (:state (queue! :input id))))
    (is (= :not-found (f/error-code (other! svc [(str (random-uuid))] run-id id))))
    (is (= :applied (:state (other! svc scope run-id id))))
    (is (= :verified (:state (other! svc scope run-id id))))
    (is (= [[scope run-id id] [scope run-id id]] @prior-calls))
    (is (= 1 (count @effects)))
    (is (anomaly/anomaly? (hosted/attach (update (:opts without) :service-ports dissoc :write-fence!) (:cancellation without))))
    (is (anomaly/anomaly? (hosted/attach (update (:opts without) :service-ports assoc :read-control-proof! (constantly nil)) (:cancellation without))))))

(deftest ^{:stratum 2} existing-provider-pair-retains-default-reconciliation
  (let [proof (atom nil)
        {:keys [queue! reconcile!]} (fixture {:read-control-proof! (fn [_] @proof)
                                              :apply-provider-control! #(reset! proof (f/provider-proof %))})
        id (random-uuid)]
    (is (= :queued (:state (queue! :input id))))
    (is (= :applied (:state (reconcile! id))))
    (is (= :verified (:state (reconcile! id))))
    (is (= :not-found (f/error-code (reconcile! (random-uuid)))))))

(deftest ^{:stratum 2} acceptance-recovery-defaults-to-the-configured-adapter
  (let [proof (atom nil)
        {:keys [svc store run-id acting reconcile!]}
        (fixture {:read-acceptance-proof! (fn [_] @proof)
                  :apply-acceptance! (fn [{:acceptance/keys [run-id intent]}]
                                       (let [request (:intent/request intent)]
                                         (reset! proof {:proof/receipt-id (random-uuid)
                                                        :proof/run-id run-id :proof/control-id (:control-id request)
                                                        :proof/policy-revision (get-in request [:expected :policy-revision])
                                                        :proof/candidate-hash (get-in request [:expected :candidate-hash])
                                                        :proof/decision (get-in request [:payload :decision])
                                                        :proof/sha256 (apply str (repeat 64 "a"))})))})
        id (random-uuid)]
    (f/walked store run-id 1 4)
    (let [{:keys [revision domain policy-revision]} (service/inspect svc acting run-id)
          request (contract/write-value contract/ControlRequest
                                        {:api-version "1.0" :control-id id :kind :acceptance-decision
                                         :payload {:decision :approve}
                                         :expected {:job-revision revision :policy-revision policy-revision
                                                    :candidate-hash (:candidate-hash domain)}})]
      (is (= :queued (:state (service/queue-control! svc acting run-id request))))
      (is (= :applied (:state (reconcile! id))))
      (is (= :verified (:state (reconcile! id)))))))

(deftest ^{:stratum 2} old-unsupported-control-does-not-block-recovery
  (let [{:keys [opts acting run-id reconcile!]} (fixture {})
        original (service/service (:service-ports opts))
        id (random-uuid)]
    (is (= :queued (:state (service/queue-control! original acting run-id (f/provider-control-request :input id)))))
    (is (= :anomalies.job-service/hosted-control-recovery-unsupported (anomaly/subtype (reconcile! id))))))

(deftest ^{:stratum 2} removed-prior-provider-pair-does-not-hold-recovery
  (let [{:keys [opts cancellation queue! run-id scope]}
        (fixture {:read-control-proof! (constantly nil) :apply-provider-control! f/provider-proof})
        id (random-uuid)]
    (is (= :queued (:state (queue! :input id))))
    (doseq [changed [(update opts :service-ports dissoc :read-control-proof! :apply-provider-control!)
                     (update opts :service-ports assoc :provider-control-kinds #{:cancel}
                             :read-control-proof! (fn [_] (throw (AssertionError. "Unsupported proof read")))
                             :apply-provider-control! (fn [_] (throw (AssertionError. "Unsupported effect"))))]]
      (let [attached (hosted/attach changed cancellation)
            reopened (service/service (:service-ports attached))
            reconcile! (get-in attached [:recovery :reconcile-control!])]
        (is (= :anomalies.job-service/hosted-control-recovery-unsupported
               (anomaly/subtype (reconcile! reopened scope run-id id))))))))

(deftest ^{:stratum 2} policy-revoked-during-final-readiness-is-refused
  (let [{:keys [queue! reconcile! effects on-fence on-probe policy]} (fixture {})
        id (random-uuid)]
    (is (= :queued (:state (queue! :cancel id))))
    (reset! on-fence (on-second-fence #(reset! on-probe (fn [] (reset! policy "r2")))))
    (is (= :stale (f/error-code (reconcile! id))))
    (is (empty? @effects))))

(deftest ^{:stratum 2} delegated-legacy-controls-remain-non-provider-backed
  (let [{:keys [opts cancellation acting run-id scope store]} (fixture {})
        prior! (fn [& args] (last args))
        attached (hosted/attach (assoc opts :recovery {:reconcile-control! prior!}) cancellation)
        svc (service/service (:service-ports attached)) id (random-uuid)]
    (is (= :queued (:state (service/queue-control! svc acting run-id (f/provider-control-request :input id)))))
    (is (not (contains? (get-in (store/read-run store run-id) [:job-store/run :run/controls id]) :provider-attempt)))
    (is (= id ((get-in attached [:recovery :reconcile-control!]) svc scope run-id id)))
    (is (anomaly/anomaly? (hosted/attach (assoc opts :recovery {:reconcile-control! :invalid}) cancellation)))
    (is (anomaly/anomaly? (hosted/attach (assoc opts :recovery false) cancellation)))))

(comment (fixture {}))
