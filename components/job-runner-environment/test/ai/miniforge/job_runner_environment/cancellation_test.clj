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
(ns ai.miniforge.job-runner-environment.cancellation-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [ai.miniforge.job-runner-environment.interface.cancellation :as cancellation]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.interface.placement-evidence :as placement-evidence]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture []
  (let [tenant (random-uuid) principal (random-uuid) run-id (random-uuid) task (random-uuid)
        digest (hash/content-hash :fixture) at (Instant/now)
        acting {:acting/tenant-id tenant :acting/principal-id principal :acting/established-at (str at)}
        request {:environment/contract-version env/contract-version :environment/placement-id digest
                 :environment/tenant-id tenant :environment/principal-id principal :environment/run-id run-id
                 :environment/task-id task :environment/template-hash digest :environment/policy-hash digest
                 :environment/isolation :isolation/dedicated-kernel :environment/expires-at (.plusSeconds at 60)
                 :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024}}
        lease {:lease/tenant-id tenant :lease/run-id run-id :lease/task-id task :lease/environment-uid "fixture-uid" :lease/generation 1}
        worker-binding {:worker/contract-version worker/contract-version :worker/tenant-id tenant :worker/principal-id principal
                        :worker/run-id run-id :worker/task-id task :worker/environment-uid "fixture-uid" :worker/lease-generation 1
                        :worker/grant-id (random-uuid) :worker/config-digest digest :worker/attempt 1}
        intent {:intent/tenant-id tenant :intent/principal-id principal :intent/policy-revision "r1"
                :intent/request {:kind :cancel :control-id (random-uuid) :api-version "1.0" :expected {:job-revision 1} :payload {}}}]
    {:handoff {:placement/id digest :placement/acting acting :placement/request request :placement/lease lease
               :placement/binding worker-binding :placement/attempt 1
               :placement/grant-id (:worker/grant-id worker-binding) :placement/config-digest digest
               :placement/state :pending}
     :binding {:control/scope (mapv str [tenant principal]) :control/run-id run-id :control/attempt 1
               :control/intent intent :control/intent-hash (hash/content-hash intent) :control/observed-job-revision 2}}))

(defn- ^{:stratum 0} confirmable-ledger [confirmed?]
  (let [delegate (ledger/memory-ledger)]
    (reify store/LedgerStore
      (read-entry [_ key] (store/read-entry delegate key))
      (write-entry! [_ key revision entry] (store/write-entry! delegate key revision entry))
      (entries [_] (store/entries delegate))
      store/ConfirmEntry
      (confirm-entry! [_ key expected]
        (if (and @confirmed? (= expected (store/read-entry delegate key)))
          expected
          (anomaly/anomaly :unavailable "fixture confirmation unavailable" {}))))))

(defn- ^{:stratum 0} callbacks [receipt-store current]
  (cancellation/ports {:environment :fixture :receipt-store receipt-store :receipt-store-pin :fixture
                       :authority {:lease-store-pin! (constantly :fixture) :close-placement! identity
                                   :revoke-credential! identity :finish-placement! identity}
                       :with-current-placement! (fn [_ apply!] (apply! @current))}))

(defn- ^{:stratum 0} with-fakes [f]
  (with-redefs [env/durable-lease-store? (constantly true)
                ledger/durable? (constantly true)
                ledger/pin-store (fn [receipt-store _] receipt-store)
                cleanup/pinned-controller (constantly :pinned)]
    (f)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-cancel-does-not-publish-unverified-cleanup-and-replays-the-receipt
  (with-fakes
    (fn []
      (let [{:keys [handoff binding]} (fixture)
            lease (:placement/lease handoff)
            confirmed? (atom true)
            receipt-store (confirmable-ledger confirmed?)
            current (atom handoff) deleted? (atom false) events (atom [])
            {:keys [read-control-proof! apply-provider-control!]} (callbacks receipt-store current)]
        (with-redefs [placement-evidence/read-attachment (fn [& _] @current)
                      env/placement-lease (fn [& _] (:placement/lease @current))
                      env/placement-deleted? (fn [& _] @deleted?)
                      env/cancel! (fn [_ acting received] (swap! events conj [:cancel acting received]) {:call/outcome :outcome/uncertain})
                      cleanup/finish! (fn [& _] (swap! events conj :cleanup) @deleted?)]
          (is (nil? (read-control-proof! binding)))
          (is (anomaly/anomaly? (apply-provider-control! binding)))
          (is (= [[:cancel (:placement/acting handoff) lease] :cleanup] @events))
          (is (nil? (read-control-proof! binding)))
          (is (= 1 (:ledger/revision (first (store/entries receipt-store)))))
          (reset! confirmed? false)
          (is (anomaly/anomaly? (apply-provider-control! binding)))
          (is (anomaly/anomaly? (read-control-proof! binding)))
          (is (= 2 (count @events)))
          (reset! confirmed? true)
          (reset! current (-> handoff (update-in [:placement/lease :lease/generation] inc)
                              (update-in [:placement/binding :worker/lease-generation] inc)))
          (is (anomaly/anomaly? (apply-provider-control! binding)))
          (is (= 2 (count @events)))
          (reset! current handoff)
          (reset! deleted? true)
          (let [restarted (callbacks receipt-store current)
                proof ((:apply-provider-control! restarted) binding)]
            (is (= (:control/run-id binding) (:proof/run-id proof)))
            (is (= (:control/intent-hash binding) (:proof/intent-hash proof)))
            (is (= proof ((:read-control-proof! restarted) binding)))
            (is (= proof ((:apply-provider-control! restarted) binding)))
            (is (= 3 (count @events)))
            (is (anomaly/anomaly? ((:read-control-proof! restarted) (update binding :control/attempt inc))))))))))

(deftest ^{:stratum 1} test-cancel-refuses-unbound-lease-or-attempt-before-recording
  (with-fakes
    (fn []
      (let [{:keys [handoff binding]} (fixture)
            receipt-store (confirmable-ledger (atom true)) current (atom handoff) original (atom nil)
            apply! (:apply-provider-control! (callbacks receipt-store current))]
        (with-redefs [env/placement-lease (fn [& _] @original)
                      env/cancel! (fn [& _] (throw (AssertionError. "unexpected cancel")))]
          (is (anomaly/anomaly? (apply! binding)))
          (reset! original (:placement/lease handoff))
          (is (anomaly/anomaly? (apply! (update binding :control/attempt inc))))
          (reset! current (assoc-in handoff [:placement/binding :worker/grant-id] (random-uuid)))
          (is (anomaly/anomaly? (apply! binding)))
          (is (anomaly/anomaly? (apply! (assoc-in binding [:control/scope 0] (str (random-uuid))))))
          (is (empty? (store/entries receipt-store))))))))
