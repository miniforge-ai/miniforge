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
(ns ai.miniforge.job-runner-environment.successor-cancellation-adapter-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface.cancellation :as cancellation]
   [ai.miniforge.job-runner-environment.successor-cancellation-fence-test :as placed]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.interface.cancellation-fence :as fence]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} control-binding [{:stop/keys [scope run-id job-attempt control-id]}]
  (let [intent {:intent/tenant-id (parse-uuid (first scope)) :intent/principal-id (parse-uuid (second scope))
                :intent/policy-revision "r1"
                :intent/request {:kind :cancel :control-id control-id :api-version "1.0"
                                 :expected {:job-revision 1} :payload {}}}]
    {:control/scope scope :control/run-id run-id :control/attempt job-attempt
     :control/intent intent :control/intent-hash (hash/content-hash intent) :control/observed-job-revision 2}))

(defn- ^{:stratum 0} callbacks [environment authority receipt-store receipt-pin current! successor-fencing?]
  (cancellation/ports {:environment environment :authority authority :receipt-store receipt-store
                       :receipt-store-pin receipt-pin :with-current-placement! current!
                       :successor-fencing? successor-fencing?}))

(defn- ^{:stratum 0} no-dispatch! [& _]
  (throw (AssertionError. "Proof replay must not dispatch a native stop")))

(defn- ^{:stratum 0} chain! [root]
  (let [{:keys [environment options]} (fixture/runtime root)
        authority (placed/authority-for options)
        _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
        plan (fixture/plan root (random-uuid) {})
        job (placed/root-for plan)
        source (placed/attach! environment authority plan (placed/root-placement! authority plan options))
        next-plan (placed/next-plan! root plan)
        _ (placed/approve-and-settle! environment authority source)
        child (placed/attach! environment authority next-plan (placed/reserve! authority source next-plan options))
        receipt-path (str root "/cancel-receipts")
        receipt-store (ledger/file-ledger receipt-path)
        receipt-pin (store/store-identity! receipt-store true)]
    {:environment environment :authority authority :options options :job job :source source :child child
     :receipt-path receipt-path :receipt-store receipt-store :receipt-pin receipt-pin}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} cancellation-fences-and-stops-the-successor-but-proves-the-root-attempt
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority job source child receipt-store receipt-pin]} (chain! root)
            {:placement/keys [id acting lease binding]} child
            control (control-binding job)
            _ (is (:ledger/revision ((:record-launch! authority) binding fixture/profile "https://fixture.invalid/v1")))
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)
            lookup! (fn [_ apply!] (apply! ((:supervised-placement! authority) (:stop/run-id job) 1)))
            child-as-root (fn [_ apply!] (apply! child))
            legacy (callbacks environment authority receipt-store receipt-pin child-as-root false)
            wrong-root (callbacks environment authority receipt-store receipt-pin child-as-root true)
            ports (callbacks environment authority receipt-store receipt-pin lookup! true)
            cancelled (atom []) cancel! env/cancel!]
        (is (string? (:credential/token credential)))
        (is (anomaly/anomaly? ((:apply-provider-control! legacy) control)))
        (is (anomaly/anomaly? ((:apply-provider-control! wrong-root) control)))
        (is (empty? (store/entries receipt-store)))
        (with-redefs [env/cancel! (fn [controller acting target]
                                    (swap! cancelled conj target)
                                    (cancel! controller acting target))]
          (let [proof ((:apply-provider-control! ports) control)
                stored (get-in (first (store/entries receipt-store)) [:ledger/entry :cancel/target])]
            (is (= [lease] @cancelled))
            (is (not= lease (:placement/lease source)))
            (is (= 1 (:proof/attempt proof)))
            (is (= 2 (get-in stored [:placement/binding :worker/attempt])))
            (is (= id (get-in stored [:placement/stop-fence :stop/placement-id])))
            (is (= proof ((:read-control-proof! ports) control)))
            (is (= [lease] @cancelled))
            (is (true? (env/placement-deleted? environment acting lease)))
            (is (anomaly/anomaly? ((:renew-placement-credential! authority) id acting binding fixture/profile (:credential/id credential))))))))))

(deftest ^{:stratum 1} lost-target-publication-reconciles-an-acknowledged-successor-stop
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority options job child receipt-path receipt-store receipt-pin]} (chain! root)
            control (control-binding job)
            fenced (fence/fence! environment (assoc job :stop/intent-hash (:control/intent-hash control)))]
        (is (= (:placement/id child) (:placement/id fenced)))
        (is (empty? (store/entries receipt-store)))
        (is (= :cancelled ((:reconcile-placement-outcome! authority) (:placement/id child))))
        (is (not (true? (env/placement-deleted? environment (:placement/acting child) (:placement/lease child)))))
        (let [peer (placed/authority-for options)
              reopened (ledger/file-ledger receipt-path)
              ports (callbacks environment peer reopened receipt-pin no-dispatch! true)]
          (with-redefs [env/cancel! no-dispatch!]
            (let [proof ((:read-control-proof! ports) control)
                  stored (get-in (first (store/entries reopened)) [:ledger/entry :cancel/target])]
              (is (uuid? (:proof/receipt-id proof)))
              (is (= 1 (:proof/attempt proof)))
              (is (= 2 (get-in stored [:placement/binding :worker/attempt])))
              (is (= (:placement/stop-fence fenced) (:placement/stop-fence stored)))
              (is (true? (env/placement-deleted? environment (:placement/acting child) (:placement/lease child))))
              (is (= proof ((:read-control-proof! ports) control))))))))))

(deftest ^{:stratum 1} failed-settled-leaf-fences-continuation-without-a-new-native-stop
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority job child receipt-store receipt-pin]} (chain! root)
            control (control-binding job)
            lookup! (fn [_ apply!] (apply! ((:supervised-placement! authority) (:stop/run-id job) 1)))
            ports (callbacks environment authority receipt-store receipt-pin lookup! true)]
        (placed/approve-and-settle! environment authority child)
        (with-redefs [env/cancel! no-dispatch!]
          (let [proof ((:apply-provider-control! ports) control)
                stored (get-in (first (store/entries receipt-store)) [:ledger/entry :cancel/target])]
            (is (= 1 (:proof/attempt proof)))
            (is (= :continuation-stopped (get-in stored [:placement/stop-fence :stop/admission])))
            (is (= :failed ((:reconcile-placement-outcome! authority) (:placement/id child))))
            (is (= proof ((:read-control-proof! ports) control)))))))))
