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
(ns ai.miniforge.agent-environments.hosted-cancellation-attachment-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.agent-environments.hosted-cancellation-test :as fixture]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-runner-environment.interface :as hosted-runner]
   [ai.miniforge.job-runner-environment.interface.cancellation :as cancellation]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-service.interface.hosted-cancellation :as composition]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} service-options [job-ledger]
  (let [identity (caller/reference-adapter caller/conformance-scenario)
        gate (Object.)]
    {:ledger job-ledger
     :service-ports {:authenticator identity :authorizer identity
                     :workflows [{:id "implement" :version "1.0.0" :input-schema {}}]
                     :store-write-ready? #(job-store/probe-ledger-write! job-ledger)
                     :ownership-ready? (constantly true)
                     :confirm-control-target! (constantly true)
                     :write-fence! (fn [commit! _] (locking gate (commit!)))
                     :runner (reify runner/JobRunner
                               (start! [_ launch] {:job-runner/run-id (:launch/run-id launch)})
                               (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}}))}}))

(defn- ^{:stratum 0} fixture-owner []
  (let [members (:directory/members caller/conformance-scenario)
        owner (some (fn [[id member]]
                      (when (= "alice" (get-in member [:member/principal :principal/display-name])) id))
                    members)]
    {:material/caller-id "app-a" :material/principal-id owner}))

(defn- ^{:stratum 0} attached-service [options authority environment receipt-store receipt-pin & [factory successor-fencing?]]
  (anomaly/let-ok [composed (composition/attach options {:cancellation-ports! (or factory cancellation/ports)
                                                         :authority authority :environment environment
                                                         :successor-fencing? successor-fencing?
                                                         :receipt-store receipt-store :receipt-store-pin receipt-pin})
                   store (job-store/ledger-backed-store (:ledger composed))
                   svc (service/service (assoc (:service-ports composed) :store store))]
    {:svc svc :reconcile! (partial (get-in composed [:recovery :reconcile-control!]) svc)}))

(defn- ^{:stratum 0} runtime [root]
  (let [pin (select-keys (grant/open-admission-store! root) [:store/id :store/backend :store/lock-domain])
        environment (env/create-controller {:provider (env/fake-provider) :clock #(Instant/now)
                                            :emit! (constantly nil) :persist! (constantly nil)
                                            :ledger (env/file-ledger (str root "/leases"))
                                            :model-grant-directory root :model-authority-pin pin})
        authority-options {:environment environment :generate! (constantly nil) :credential-ttl-seconds 60}
        authority (model/hosted-authority authority-options)]
    (is (true? ((:placement-ready? authority))))
    {:environment environment :authority authority :authority-options authority-options}))

(defn- ^{:stratum 0} admit! [svc owner job-store]
  (let [submitted (service/submit! svc owner "fixture"
                                   (contract/write-value contract/SubmitRequest
                                                         {:api-version "1.0" :workflow {:id "implement" :version "1.0.0"} :inputs {}}))
        run-id (get-in submitted [:job-service/job :run-id])
        scope (:job-store/scope (job-store/read-run job-store run-id))
        control-id (random-uuid)
        request (contract/write-value contract/ControlRequest
                                      {:api-version "1.0" :control-id control-id :kind :cancel
                                       :payload {} :expected {:job-revision 1}})]
    (is (uuid? run-id))
    (is (= 1 (get-in (job-store/append-event! job-store run-id 0 {:event/dimension :execution :event/to :running :event/at (Instant/now)})
                     [:job-store/run :run/revision])))
    {:run-id run-id :scope scope :control-id control-id :request request}))

(defn- ^{:stratum 0} successor! [root environment authority source]
  (let [{:placement/keys [id acting request binding]} source
        now (Instant/now)
        checkpoint {:checkpoint/source binding
                    :checkpoint/workflow {:workflow/id (:worker/run-id binding) :checkpoint/generation "fixture"
                                          :checkpoint/content-hash (hash/content-hash :fixture) :checkpoint/recorded-at now}
                    :checkpoint/artifacts {}}
        proof {:proof/receipt-id (random-uuid) :proof/run-id (:worker/run-id binding)
               :proof/sha256 (hash/content-hash :receipt) :proof/candidate-hash (hash/content-hash checkpoint)
               :proof/decision :approve}
        accepted (acceptance/open! environment (fn [requested] (when (= requested checkpoint) proof)))
        _ (is (= checkpoint (:checkpoint/candidate ((:record-accepted! accepted) checkpoint))))
        _ (is (true? ((:record-placement-outcome! authority) id :failed)))
        _ (is (true? (hosted-runner/recover-placement! environment authority source)))
        provision (fixture/issue! root acting :effect/provision (select-keys request [:environment/tenant-id :environment/run-id :environment/task-id]) now)
        spend (fixture/issue! root acting :effect/spend (select-keys binding [:worker/tenant-id :worker/run-id :worker/task-id]) now)
        config {:config/worker :worker/codex :config/workdir "/work" :config/model (:model/id fixture/profile)}
        intent ((:reserve-successor! authority) id acting (dissoc request :environment/placement-id) 2 config
                                                (:grant/id provision) (:grant/id spend) {:prompt "fixture" :profile fixture/profile :gateway-url "https://fixture.invalid/v1"})
        lease (:environment/lease (env/acquire! environment acting provision (:placement/request intent)))
        worker (worker/bind acting lease spend config 2)]
    (is (:ledger/revision ((:record-placement-lease! authority) (:placement/id intent) lease worker)))
    (is (:ledger/revision ((:record-launch! authority) worker fixture/profile "https://fixture.invalid/v1")))
    {:id (:placement/id intent) :lease lease :acting acting :binding worker
     :credential ((:issue-turn-credential! authority) (:placement/id intent) acting worker fixture/profile)}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} supervised-service-recovers-a-lost-cancellation-receipt
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority authority-options]} (runtime root)
            job-ledger (ledger/file-ledger (str root "/jobs"))
            job-store (job-store/ledger-backed-store job-ledger)
            receipt-path (str root "/receipts")
            receipt-store (ledger/file-ledger receipt-path)
            receipt-pin (store/store-identity! receipt-store true)
            options (service-options job-ledger)
            owner (fixture-owner)
            {:keys [svc reconcile!]} (attached-service options authority environment (fixture/->ReceiptWriteFault receipt-store) receipt-pin)
            {:keys [run-id scope control-id request]} (admit! svc owner job-store)
            {:keys [handoff]} (fixture/placed! root environment authority {:scope scope :run-id run-id})
            {:placement/keys [id lease acting binding]} handoff
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)]
        (is (= id (:placement/id ((:supervised-placement! authority) run-id 1))))
        (is (string? (:credential/token credential)))
        (is (= :queued (:state (service/queue-control! svc owner run-id request))))
        (with-redefs [env/cancel! (fn [& _]
                                    (is (anomaly/anomaly? ((:record-placement-outcome! authority) id :completed)))
                                    (throw (ex-info "Fixture lost cancellation dispatch" {})))]
          (is (anomaly/anomaly? (reconcile! scope run-id control-id))))
        (is (= :cancelled ((:reconcile-placement-outcome! authority) id)))
        (is (not (true? (env/placement-deleted? environment acting lease))))
        (is (anomaly/anomaly? ((:renew-placement-credential! authority) id acting binding fixture/profile (:credential/id credential))))
        (is (anomaly/anomaly? ((:with-worker-record! authority) id binding
                                                                (fn [& _] (throw (AssertionError. "Worker operation admitted after cancellation"))))))
        (with-redefs [env/cancel! fixture/no-reapply!]
          (is (anomaly/anomaly? (reconcile! scope run-id control-id))))
        (is (= :queued (:state (service/inspect-control svc owner run-id control-id))))
        (is (true? (env/placement-deleted? environment acting lease)))
        (let [peer (model/hosted-authority authority-options)
              {:keys [svc reconcile!]} (attached-service options peer environment (ledger/file-ledger receipt-path) receipt-pin)]
          (is (= :settled (:placement/state ((:supervised-placement! peer) run-id 1))))
          (with-redefs [env/cancel! fixture/no-reapply!]
            (is (= :applied (:state (reconcile! scope run-id control-id))))
            (is (= :verified (:state (reconcile! scope run-id control-id)))))
          (is (= :cancelled (get-in (service/inspect svc owner run-id) [:execution :state])))
          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting binding fixture/profile (:credential/id credential)))))))))

(deftest ^{:stratum 1} terminal-outcome-racing-confirmed-cancellation-cannot-dispatch-a-native-stop
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority]} (runtime root)
            job-ledger (ledger/file-ledger (str root "/jobs"))
            job-store (job-store/ledger-backed-store job-ledger)
            receipt-store (ledger/file-ledger (str root "/receipts"))
            receipt-pin (store/store-identity! receipt-store true)
            owner (fixture-owner)
            factory (fn [{:keys [with-current-placement!] :as options}]
                      (cancellation/ports
                       (assoc options :with-current-placement!
                              (fn [binding effect!]
                                (with-current-placement! binding
                                  (fn [{:placement/keys [id request] :as handoff}]
                                    ;; The supervised runner publishes terminal only after verified cleanup.
                                    (is (true? ((:record-placement-outcome! authority) id :completed)))
                                    (is (true? (hosted-runner/recover-placement! environment authority handoff)))
                                    (is (= 3 (get-in (job-store/append-event! job-store (:environment/run-id request) 2
                                                                              {:event/dimension :execution :event/to :completed
                                                                               :event/at (Instant/now)})
                                                     [:job-store/run :run/revision])))
                                    (effect! handoff)))))))
            {:keys [svc reconcile!]} (attached-service (service-options job-ledger) authority environment receipt-store receipt-pin factory)
            {:keys [run-id scope control-id request]} (admit! svc owner job-store)
            {:keys [handoff]} (fixture/placed! root environment authority {:scope scope :run-id run-id})]
        (is (= :queued (:state (service/queue-control! svc owner run-id request))))
        (with-redefs [env/cancel! fixture/no-reapply!]
          (is (anomaly/anomaly? (reconcile! scope run-id control-id)))
          (is (= :refused (:state (reconcile! scope run-id control-id)))))
        (is (nil? (get-in (first (store/entries receipt-store)) [:ledger/entry :cancel/proof])))
        (is (= :refused (:state (service/inspect-control svc owner run-id control-id))))
        (is (= :completed (get-in (service/inspect svc owner run-id) [:execution :state])))
        (is (true? (env/placement-deleted? environment (:placement/acting handoff) (:placement/lease handoff))))))))

(deftest ^{:stratum 1} composed-control-fences-the-successor-and-verifies-the-root-cancellation
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority]} (runtime root)
            job-ledger (ledger/file-ledger (str root "/jobs"))
            job-store (job-store/ledger-backed-store job-ledger)
            receipt-store (ledger/file-ledger (str root "/receipts"))
            receipt-pin (store/store-identity! receipt-store true)
            owner (fixture-owner)
            {:keys [svc reconcile!]} (attached-service (service-options job-ledger) authority environment receipt-store receipt-pin nil true)
            {:keys [run-id scope control-id request]} (admit! svc owner job-store)
            {:keys [handoff]} (fixture/placed! root environment authority {:scope scope :run-id run-id})
            {:keys [id lease acting binding credential]} (successor! root environment authority handoff)
            stops (atom []) cancel! env/cancel!]
        (is (string? (:credential/token credential)))
        (is (= :queued (:state (service/queue-control! svc owner run-id request))))
        (with-redefs [env/cancel! (fn [controller acting target]
                                    (swap! stops conj target)
                                    (cancel! controller acting target))]
          (is (= :applied (:state (reconcile! scope run-id control-id))))
          (is (= :verified (:state (reconcile! scope run-id control-id)))))
        (is (= [lease] @stops))
        (is (= :cancelled (get-in (service/inspect svc owner run-id) [:execution :state])))
        (let [{:cancel/keys [proof target]} (:ledger/entry (first (store/entries receipt-store)))]
          (is (= 1 (:proof/attempt proof)))
          (is (= id (:placement/id target)))
          (is (= 2 (get-in target [:placement/binding :worker/attempt])))
          (is (= control-id (get-in target [:placement/stop-fence :stop/root :stop/control-id])))
          (is (= (:proof/intent-hash proof) (get-in target [:placement/stop-fence :stop/root :stop/intent-hash]))))
        (is (= :failed ((:reconcile-placement-outcome! authority) (:placement/id handoff))))
        (is (= :cancelled ((:reconcile-placement-outcome! authority) id)))
        (is (true? (env/placement-deleted? environment acting lease)))
        (is (anomaly/anomaly? ((:renew-placement-credential! authority) id acting binding fixture/profile (:credential/id credential))))))))

(deftest ^{:stratum 1} terminal-successor-failure-refuses-unadmitted-cancellation
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority]} (runtime root)
            job-ledger (ledger/file-ledger (str root "/jobs"))
            job-store (job-store/ledger-backed-store job-ledger)
            receipts (ledger/file-ledger (str root "/receipts"))
            pin (store/store-identity! receipts true)
            owner (fixture-owner)
            {:keys [svc reconcile!]} (attached-service (service-options job-ledger) authority environment receipts pin nil true)
            {:keys [run-id scope control-id request]} (admit! svc owner job-store)
            {:keys [handoff]} (fixture/placed! root environment authority {:scope scope :run-id run-id})
            {:keys [id acting lease]} (successor! root environment authority handoff)
            leaf ((:successor-placement! authority) (:placement/id handoff))]
        (is (= :queued (:state (service/queue-control! svc owner run-id request))))
        (is (true? ((:record-placement-outcome! authority) id :failed)))
        (is (true? (hosted-runner/recover-placement! environment authority leaf)))
        (is (= 3 (get-in (job-store/append-event! job-store run-id 2 {:event/dimension :execution :event/to :failed
                                                                      :event/at (Instant/now)}) [:job-store/run :run/revision])))
        (with-redefs [env/cancel! fixture/no-reapply!]
          (is (= :refused (:state (reconcile! scope run-id control-id)))))
        (is (= :failed (get-in (service/inspect svc owner run-id) [:execution :state])))
        (is (empty? (store/entries receipts)))
        (is (true? (env/placement-deleted? environment acting lease)))))))

(deftest ^{:stratum 1} terminal-cancellation-with-no-placement-confirms-non-dispatch
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment authority]} (runtime root)
            job-ledger (ledger/file-ledger (str root "/jobs"))
            job-store (job-store/ledger-backed-store job-ledger)
            receipts (ledger/file-ledger (str root "/receipts"))
            pin (store/store-identity! receipts true)
            owner (fixture-owner)
            {:keys [svc reconcile!]} (attached-service (service-options job-ledger) authority environment receipts pin)
            {:keys [run-id scope control-id request]} (admit! svc owner job-store)
            placements (io/file (grant/model-control-directory (env/model-authority-store environment)) "placements")]
        (is (= :queued (:state (service/queue-control! svc owner run-id request))))
        (is (anomaly/anomaly? (reconcile! scope run-id control-id)))
        (is (= 3 (get-in (job-store/append-event! job-store run-id 2 {:event/dimension :execution :event/to :failed
                                                                      :event/at (Instant/now)}) [:job-store/run :run/revision])))
        (doseq [directory [(io/file root "receipts") placements]]
          (let [moved (io/file (.getParentFile directory) (str "unavailable-" (random-uuid)))]
            (is (.renameTo directory moved))
            (try
              (is (anomaly/anomaly? (reconcile! scope run-id control-id)))
              (is (= :queued (:state (service/inspect-control svc owner run-id control-id))))
              (finally (is (.renameTo moved directory))))))
        (with-redefs [env/cancel! fixture/no-reapply!]
          (is (= :refused (:state (reconcile! scope run-id control-id)))))
        (is (empty? (store/entries receipts)))))))
