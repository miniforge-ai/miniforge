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
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} proof [{:control/keys [run-id attempt intent intent-hash]}]
  {:proof/run-id run-id :proof/control-id (get-in intent [:intent/request :control-id])
   :proof/attempt attempt :proof/intent-hash intent-hash
   :proof/receipt-id (random-uuid) :proof/sha256 (apply str (repeat 64 "a"))})

(defn- ^{:stratum 0} code [answer]
  (get-in answer [:anomaly/data :job-service/error]))

(defn- ^{:stratum 0} request [kind control-id & [revision]]
  (let [expected {:job-revision (or revision 1)}
        [payload expected] (case kind
                             :input [{:value {"text" "fixture"}} expected]
                             :approval-decision [{:decision :approve}
                                                 (assoc expected :approval-id (random-uuid) :policy-revision "r1")]
                             [{} expected])]
    (contract/write-value contract/ControlRequest
                          {:api-version "1.0" :control-id control-id :kind kind
                           :payload payload :expected expected})))

(deftest ^{:stratum 0} provider-callbacks-must-be-configured-as-a-pair
  (let [callbacks {:read-control-proof! (constantly nil) :apply-provider-control! (constantly nil)}]
    (doseq [key (keys callbacks)]
      (is (= :anomalies.job-service/invalid-ports
             (anomaly/subtype (service/service (f/ports (select-keys callbacks [key])))))))
    (is (not (anomaly/anomaly? (service/service (f/ports callbacks)))))
    (is (not (anomaly/anomaly? (service/service (f/ports {})))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} accepted-provider-effects-can-be-reconciled-after-lost-replies
  (doseq [kind [:input :cancel :approval-decision]]
    (let [ledger (store/memory-store)
          saved (atom nil)
          calls (atom [])
          current? (atom true)
          read-proof (fn [_] @saved)
          apply-effect (fn [binding]
                         (swap! calls conj binding)
                         (reset! saved (proof binding))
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
      (is (= :queued (:state (service/queue-control! svc owner run-id (request kind control-id)))))
      (is (= :not-found (code (service/reconcile-provider-control! svc (pop scope) run-id control-id))))
      (is (= :not-write-ready (code (reconcile! (assoc svc :write-fence! (fn [_ refused] refused))))))
      (reset! current? false)
      (is (= :stale (code (reconcile! svc))))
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

(deftest ^{:stratum 1} provider-supervisors-can-classify-missing-and-unavailable-runs
  (let [svc (service/service (f/ports {}))
        reconcile! #(service/reconcile-provider-control! svc [] (random-uuid) (random-uuid))]
    (is (= :not-found (code (reconcile!))))
    (with-redefs [store/read-run (constantly f/down)]
      (is (= :not-write-ready (code (reconcile!)))))))

(deftest ^{:stratum 1} input-requires-a-claimed-provider-attempt
  (let [ledger (store/memory-store)
        calls (atom [])
        svc (service/service
             (f/ports {:store ledger :authorizer f/allowing :confirm-control-target! (constantly true)
                       :read-control-proof! (constantly nil)
                       :apply-provider-control! (fn [binding] (swap! calls conj binding) (proof binding))}))
        owner (f/as "alice")
        run-id (get-in (service/submit! svc owner "input" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        control-id (random-uuid)]
    (is (= :stale (code (service/queue-control! svc owner run-id (request :input control-id 0)))))
    (is (empty? (:job-store/events (store/run-history ledger run-id))))
    (f/walked ledger run-id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner run-id (request :input control-id)))))
    (is (= :applied (:state (service/reconcile-provider-control! svc scope run-id control-id))))
    (let [completion (store/append-event! ledger run-id 3 (nth f/walk 2))
          revision (get-in completion [:job-store/run :run/revision])]
      (is (= 4 revision))
      (is (= :stale (code (service/queue-control! svc owner run-id (request :input (random-uuid) revision)))))
      (is (= [:running :queued :applied :completed]
             (mapv :event/to (:job-store/events (store/run-history ledger run-id))))))
    (is (= [1] (mapv :control/attempt @calls)))))

(deftest ^{:stratum 1} later-queue-entries-do-not-stale-an-unchanged-target
  (let [ledger (store/memory-store)
        calls (atom [])
        apply! (fn [binding] (swap! calls conj binding) (proof binding))
        svc (service/service (f/ports {:store ledger :authorizer f/allowing
                                       :confirm-control-target! (constantly true)
                                       :read-control-proof! (constantly nil) :apply-provider-control! apply!}))
        owner (f/as "alice")
        id (get-in (service/submit! svc owner "inputs" (f/body "fixture")) [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger id))
        first-id (random-uuid)
        second-id (random-uuid)]
    (f/walked ledger id 0 1)
    (is (= :queued (:state (service/queue-control! svc owner id (request :input first-id 1)))))
    (is (= :queued (:state (service/queue-control! svc owner id (request :input second-id 2)))))
    (is (= :applied (:state (service/reconcile-provider-control! svc scope id first-id))))
    (is (= 3 (:control/observed-job-revision (first @calls))))
    (is (= :stale (code (service/reconcile-provider-control! svc scope id second-id))))
    (is (= 1 (count @calls)))))

(comment
  (accepted-provider-effects-can-be-reconciled-after-lost-replies))
