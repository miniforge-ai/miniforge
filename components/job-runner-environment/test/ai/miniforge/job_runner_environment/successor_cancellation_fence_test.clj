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
(ns ai.miniforge.job-runner-environment.successor-cancellation-fence-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface :as hosted]
   [ai.miniforge.job-runner-environment.interface.cancellation :as cancellation]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.worker-model.interface.cancellation-fence :as fence]
   [ai.miniforge.worker-model.interface.checkpoint-acceptance :as acceptance]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} authority-for [options]
  (model/hosted-authority (fixture/authority-options options)))

(defn ^{:stratum 0} root-for [plan]
  {:stop/scope (mapv str ((juxt :acting/tenant-id :acting/principal-id) (:acting plan)))
   :stop/run-id (get-in plan [:request :environment/run-id]) :stop/job-attempt (:attempt plan)
   :stop/control-id (random-uuid) :stop/intent-hash (hash/content-hash :fixture-control)})

(defn ^{:stratum 0} attach! [environment authority plan placement]
  (let [{:keys [acting provision-grant spend-grant config attempt]} plan
        lease (:environment/lease (env/acquire! environment acting provision-grant (:placement/request placement)))
        binding (worker/bind acting lease spend-grant config attempt)]
    (is (:ledger/revision ((:record-placement-lease! authority) (:placement/id placement) lease binding)))
    (assoc placement :placement/acting acting :placement/lease lease :placement/binding binding)))

(defn ^{:stratum 0} approve-and-settle! [environment authority handoff]
  (let [binding (:placement/binding handoff)
        checkpoint {:checkpoint/source binding
                    :checkpoint/workflow {:workflow/id (:worker/run-id binding) :checkpoint/generation "fixture"
                                          :checkpoint/content-hash (hash/content-hash :fixture) :checkpoint/recorded-at (Instant/now)}
                    :checkpoint/artifacts {}}
        proof {:proof/receipt-id (random-uuid) :proof/run-id (:worker/run-id binding)
               :proof/sha256 (hash/content-hash :receipt) :proof/candidate-hash (hash/content-hash checkpoint)
               :proof/decision :approve}
        accepted (acceptance/open! environment (fn [requested] (when (= requested checkpoint) proof)))]
    (is (= checkpoint (:checkpoint/candidate ((:record-accepted! accepted) checkpoint))))
    (is (true? ((:record-placement-outcome! authority) (:placement/id handoff) :failed)))
    (is (true? (hosted/recover-placement! environment authority handoff)))))

(defn- ^{:stratum 0} replacement! [root acting original]
  (let [now (Instant/now)
        fresh (grant/issue {:principal (str (:acting/principal-id acting))
                            :effect-class (:grant/effect-class original) :scope (:grant/scope original)
                            :expires-at (.plusSeconds now 240)} now)]
    (grant/register! root fresh)
    fresh))

(defn- ^{:stratum 0} launch-for [plan options]
  {:prompt (:prompt plan) :profile fixture/profile :gateway-url (:gateway-url options)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} control-binding [plan]
  (let [{:stop/keys [scope run-id job-attempt control-id]} (root-for plan)
        intent {:intent/tenant-id (parse-uuid (first scope)) :intent/principal-id (parse-uuid (second scope))
                :intent/policy-revision "r1"
                :intent/request {:kind :cancel :control-id control-id :api-version "1.0"
                                 :expected {:job-revision 1} :payload {}}}]
    {:control/scope scope :control/run-id run-id :control/attempt job-attempt
     :control/intent intent :control/intent-hash (hash/content-hash intent) :control/observed-job-revision 2}))

(defn ^{:stratum 1} root-placement! [authority plan options]
  (let [{:keys [acting request attempt config spend-grant]} plan]
    ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant) (launch-for plan options))))

(defn ^{:stratum 1} next-plan! [root plan]
  (-> plan
      (update :attempt inc)
      (update :provision-grant #(replacement! root (:acting plan) %))
      (update :spend-grant #(replacement! root (:acting plan) %))))

(defn ^{:stratum 1} reserve! [authority predecessor plan options]
  (let [{:keys [acting request attempt config provision-grant spend-grant]} plan]
    ((:reserve-successor! authority) (:placement/id predecessor) acting request attempt config
                                     (:grant/id provision-grant) (:grant/id spend-grant) (launch-for plan options))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} fence-prevents-a-new-successor-under-the-reservation-lock
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            source (attach! environment authority plan (root-placement! authority plan options))
            next-plan (next-plan! root plan)
            entered (promise) release (promise)
            publish! durability/publish-bytes!]
        (approve-and-settle! environment authority source)
        (is (= :anomalies.job-control/not-dispatched
               (anomaly/subtype (fence/read-fence! environment job))))
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (when (str/includes? (String. ^bytes bytes "UTF-8") ":stop/target-digest")
                                                    (deliver entered true)
                                                    (deref release fixture/deref-wait-ms false))
                                                  (publish! tmp bytes place!))]
          (let [stop (future (fence/fence! environment job))]
            (try
              (is (true? (deref entered fixture/deref-wait-ms false)))
              (is (anomaly/anomaly? (reserve! (authority-for options) source next-plan options)))
              (finally (deliver release true)))
            (is (= (:placement/id source) (:placement/id (deref stop fixture/deref-wait-ms nil))))))
        (is (anomaly/anomaly? (reserve! authority source next-plan options)))
        (is (= {:placement/absent? true} ((:successor-placement! authority) (:placement/id source))))
        (is (= (:placement/id source) (:placement/id (fence/read-fence! environment job))))))))

(deftest ^{:stratum 2} fence-follows-the-exact-attached-successor-and-survives-settlement
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            source (attach! environment authority plan (root-placement! authority plan options))
            next-plan (next-plan! root plan)]
        (approve-and-settle! environment authority source)
        (let [intent (reserve! authority source next-plan options)]
          (is (= 2 (:placement/attempt intent)))
          (is (anomaly/anomaly? (fence/fence-root! environment job)))
          (is (nil? (fence/read-fence! environment job)))
          (is (anomaly/anomaly? (fence/fence! environment job)))
          (let [target (attach! environment authority next-plan intent)
                fenced (fence/fence! environment job)
                marker (:placement/stop-fence fenced)]
            (is (= (:placement/id target) (:placement/id fenced)))
            (is (= 1 (get-in marker [:stop/root :stop/job-attempt])))
            (is (= 2 (:stop/worker-attempt marker)))
            (is (= (:placement/lease target) (:placement/lease fenced)))
            (is (= :new (:placement/stop-admission fenced)))
            (is (= :replay (:placement/stop-admission (fence/read-fence! environment job))))
            (is (= marker (:placement/stop-fence (fence/fence! environment job))))
            (is (= :anomalies.job-control/not-dispatched
                   (anomaly/subtype (fence/fence! environment (assoc job :stop/control-id (random-uuid))))))
            (is (anomaly/anomaly? (fence/fence! environment (assoc-in job [:stop/scope 0] (str (random-uuid))))))
            (is (= :cancelled ((:reconcile-placement-outcome! authority) (:placement/id target))))
            (is (anomaly/anomaly? ((:record-placement-outcome! authority) (:placement/id target) :completed)))
            (is (true? (hosted/recover-placement! environment authority target)))
            (is (anomaly/anomaly? (reserve! (authority-for options) target (next-plan! root next-plan) options)))
            (let [reopened (fence/read-fence! environment job)]
              (is (= :settled (:placement/state reopened)))
              (is (= marker (:placement/stop-fence reopened))))))))))

(deftest ^{:stratum 2} unacknowledged-fence-blocks-reservation-and-reconciles-the-exact-marker
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            source (attach! environment authority plan (root-placement! authority plan options))
            next-plan (next-plan! root plan)
            interrupted? (atom false)
            publish! durability/publish-bytes!
            outage (anomaly/anomaly :unavailable "fixture stop publication interrupted" {})]
        (approve-and-settle! environment authority source)
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (cond
                                                    @interrupted? outage
                                                    (str/includes? (String. ^bytes bytes "UTF-8") ":stop/target-digest")
                                                    (do (reset! interrupted? true) outage)
                                                    :else (publish! tmp bytes place!)))]
          (is (anomaly/anomaly? (fence/fence! environment job))))
        (is @interrupted?)
        (is (anomaly/anomaly? (reserve! (authority-for options) source next-plan options)))
        (let [recovered (fence/read-fence! environment job)]
          (is (= (:placement/id source) (:placement/id recovered)))
          (is (= job (get-in recovered [:placement/stop-fence :stop/root])))
          (is (= recovered (fence/read-fence! environment job))))
        (is (anomaly/anomaly? (reserve! authority source next-plan options)))))))

(deftest ^{:stratum 2} interrupted-outcome-claim-recovers-before-marker-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            source (attach! environment authority plan (root-placement! authority plan options))
            interrupted? (atom false)
            publish! durability/publish-bytes!
            outage (anomaly/anomaly :unavailable "fixture outcome publication interrupted" {})]
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (cond
                                                    @interrupted? outage
                                                    (str/includes? (String. ^bytes bytes "UTF-8") ":placement/outcome :cancelled")
                                                    (do (reset! interrupted? true) outage)
                                                    :else (publish! tmp bytes place!)))]
          (is (anomaly/anomaly? (fence/fence! environment job)))
          (is (anomaly/anomaly? (fence/read-fence! environment job))))
        (is @interrupted?)
        (let [recovered (fence/read-fence! environment job)]
          (is (= (:placement/id source) (:placement/id recovered)))
          (is (= :cancelled-outcome (get-in recovered [:placement/stop-fence :stop/admission])))
          (is (= :cancelled ((:reconcile-placement-outcome! authority) (:placement/id source))))
          (is (anomaly/anomaly? ((:record-placement-outcome! authority) (:placement/id source) :completed))))))))

(deftest ^{:stratum 2} durable-stop-refuses-live-worker-authority-before-cleanup
  (doseq [interruption [:outcome :marker :model-claim]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [environment options commands]} (fixture/runtime root)
              generated (atom 0)
              options (assoc options :load-workflow identity :run-placed! (constantly :completed)
                             :generate! (fn [_] (swap! generated inc)))
              authority (authority-for options)
              _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
              plan (fixture/plan root (random-uuid) {})
              job (root-for plan)
              {:placement/keys [id binding lease] :as source} (attach! environment authority plan (root-placement! authority plan options))
              acting (:acting plan)
              _ (is (:ledger/revision ((:record-launch! authority) binding fixture/profile (:gateway-url options))))
              started (hosted/resume-placement! options plan source)
              digest (get-in started [:session :session/credential-id])
              token (some->> @commands (keep :exec/stdin) first str/trim)
              input "fixture context"
              effect-id (fixture/approve! root authority acting binding input)
              request {:model/effect-id effect-id :model/input input}
              publish! durability/publish-bytes!
              interrupted? (atom false)
              outage (anomaly/anomaly :unavailable "fixture cancellation publication interrupted" {})]
          (is (string? digest))
          (is (= digest (:credential/id ((:renew-placement-credential! authority) id acting binding fixture/profile digest))))
          (is (= digest (:credential/id ((:renew-active-placement-credential! authority) id acting binding fixture/profile))))
          (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input))))
          (if (= :model-claim interruption)
            (let [dispatch! env/model-dispatch!]
              (with-redefs [env/model-dispatch! (fn [& args]
                                                  (is (= :cancelled (:placement/outcome (fence/fence! environment job))))
                                                  (apply dispatch! args))]
                (is (anomaly/anomaly? (model/invoke! (:ports authority) fixture/profile token request)))))
            (do
              (with-redefs [durability/publish-bytes!
                            (fn [tmp bytes place!]
                              (let [body (String. ^bytes bytes "UTF-8")
                                    outcome? (str/includes? body ":placement/outcome :cancelled")]
                                (if (or @interrupted?
                                        (case interruption
                                          :outcome outcome?
                                          :marker (and (not outcome?) (str/includes? body ":stop/target-digest"))))
                                  (do (reset! interrupted? true) outage)
                                  (publish! tmp bytes place!))))]
                (is (anomaly/anomaly? (fence/fence! environment job))))
              (is @interrupted?)))
          (let [peer (authority-for options)
                refuse! (fn []
                          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting binding fixture/profile digest)))
                          (is (anomaly/anomaly? ((:renew-active-placement-credential! peer) id acting binding fixture/profile)))
                          (is (anomaly/anomaly? ((:issue-turn-credential! peer) id acting binding fixture/profile)))
                          (is (anomaly/anomaly? ((:with-worker-record! peer) id binding (fn [& _] (is false "Unexpected worker operation")))))
                          (is (nil? (:model/effect-id ((:prepare! peer) token fixture/profile input))))
                          (is (anomaly/anomaly? (model/invoke! (:ports peer) fixture/profile token request)))
                          (is (zero? @generated)))]
            (is (= lease (:environment/lease (env/active-lease environment acting lease))))
            (when (= :marker interruption)
              (is (= :cancelled ((:reconcile-placement-outcome! peer) id))))
            (refuse!)
            (is (= :cancelled (:placement/outcome (fence/read-fence! environment job))))
            (refuse!)
            (is (true? (hosted/recover-placement! environment peer source)))))))))

(deftest ^{:stratum 2} completed-placement-wins-before-a-fresh-cancellation
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            source (attach! environment authority plan (root-placement! authority plan options))]
        (is (true? ((:record-placement-outcome! authority) (:placement/id source) :completed)))
        (is (anomaly/anomaly? (fence/fence! environment job)))
        (is (= :anomalies.job-control/not-dispatched
               (anomaly/subtype (fence/read-fence! environment job))))
        (is (= :completed ((:reconcile-placement-outcome! authority) (:placement/id source))))))))

(deftest ^{:stratum 2} exact-root-control-wins-once-and-replay-only-cleans-up
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            source (attach! environment authority plan (root-placement! authority plan options))
            first-control (control-binding plan) other-control (control-binding plan)
            receipt-store (ledger/file-ledger (str root "/cancel-receipts"))
            receipt-pin (store/store-identity! receipt-store true)
            stale? (atom false)
            ports (cancellation/ports {:environment environment :authority authority :receipt-store receipt-store
                                       :receipt-store-pin receipt-pin :supervised-outcome-fencing? true
                                       :with-current-placement! (fn [binding apply!]
                                                                  (let [handoff ((:supervised-placement! authority) (:control/run-id binding) 1)
                                                                        stale-id (hash/content-hash :stale)]
                                                                    (apply! (cond-> handoff @stale?
                                                                                    (assoc :placement/id stale-id)
                                                                                    @stale? (assoc-in [:placement/request :environment/placement-id] stale-id)))))})
            apply! (:apply-provider-control! ports) read! (:read-control-proof! ports)
            dispatched (atom 0)]
        (is (nil? (read! first-control)))
        (reset! stale? true)
        (is (anomaly/anomaly? (apply! first-control)))
        (is (nil? ((:reconcile-placement-outcome! authority) (:placement/id source))))
        (is (nil? (read! first-control)))
        (reset! stale? false)
        (with-redefs [env/cancel! (fn [& _]
                                    (swap! dispatched inc)
                                    (throw (ex-info "Fixture lost native stop reply" {})))]
          (is (thrown? clojure.lang.ExceptionInfo (apply! first-control))))
        (is (= 1 @dispatched))
        (is (true? ((:record-placement-outcome! authority) (:placement/id source) :cancelled)))
        (is (= :anomalies.job-control/not-dispatched (anomaly/subtype (apply! other-control))))
        (is (= :anomalies.job-control/not-dispatched (anomaly/subtype (read! other-control))))
        (with-redefs [env/cancel! (fn [& _] (throw (AssertionError. "Replayed native stop")))]
          (let [proof (apply! first-control)]
            (is (uuid? (:proof/receipt-id proof)))
            (is (= proof (read! first-control)))
            (is (= 1 (count (store/entries receipt-store))))
            (is (true? (env/placement-deleted? environment (:placement/acting source) (:placement/lease source))))))))))

(deftest ^{:stratum 2} settled-index-without-lease-confirms-non-dispatch
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            {:placement/keys [id]} (root-placement! authority plan options)]
        (is (nil? (fence/read-root-fence! environment job)))
        (is (true? ((:record-placement-outcome! authority) id :failed)))
        (is (map? ((:close-placement! authority) id)))
        (is (:ledger/revision ((:finish-placement! authority) id)))
        (is (= :anomalies.job-control/not-dispatched
               (anomaly/subtype (fence/read-root-fence! environment job))))))))

(deftest ^{:stratum 2} abandoned-indexed-intent-confirms-non-dispatch-only-after-settlement
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            plan (fixture/plan root (random-uuid) {})
            job (root-for plan)
            lost? (atom false) publish! durability/publish-bytes!
            outage (anomaly/anomaly :unavailable "fixture intent publication interrupted" {})]
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (let [encoded (String. ^bytes bytes "UTF-8")]
                                                    (cond
                                                      @lost? outage
                                                      (and (str/includes? encoded ":worker-model/placement ")
                                                           (str/includes? encoded ":placement/acting"))
                                                      (do (reset! lost? true) outage)
                                                      :else (publish! tmp bytes place!))))]
          (is (anomaly/anomaly? (root-placement! authority plan options)))
          (is @lost?)
          (let [result (fence/read-root-fence! environment job)]
            (is (anomaly/anomaly? result))
            (is (not= :anomalies.job-control/not-dispatched (anomaly/subtype result)))))
        (let [id (:placement/id (first ((:pending-placements authority))))]
          (is (string? id))
          (is (= {:placement/no-acquisition? true} ((:close-placement! authority) id)))
          (is (true? ((:record-placement-outcome! authority) id :failed)))
          (is (:ledger/revision ((:finish-placement! authority) id)))
          (let [indexed ((:supervised-placement! authority) (:stop/run-id job) 1)]
            (is (= id (:placement/id indexed)))
            (is (true? (:placement/no-acquisition? indexed))))
          (is (= :anomalies.job-control/not-dispatched
                 (anomaly/subtype (fence/read-root-fence! environment job)))))))))

(deftest ^{:stratum 2} terminal-settlement-refuses-cancellation-with-an-unresolved-lease-write
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment options]} (fixture/runtime root)
            authority (authority-for options)
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            {:keys [acting provision-grant spend-grant config attempt] :as plan} (fixture/plan root (random-uuid) {})
            job (root-for plan)
            {:placement/keys [id request]} (root-placement! authority plan options)
            lease (:environment/lease (env/acquire! environment acting provision-grant request))
            binding (worker/bind acting lease spend-grant config attempt)
            lost? (atom false) publish! durability/publish-bytes!
            outage (anomaly/anomaly :unavailable "fixture lease publication interrupted" {})]
        (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                  (cond
                                                    @lost? outage
                                                    (str/includes? (String. ^bytes bytes "UTF-8") ":placement/lease")
                                                    (do (reset! lost? true) outage)
                                                    :else (publish! tmp bytes place!)))]
          (is (anomaly/anomaly? ((:record-placement-lease! authority) id lease binding))))
        (is @lost?)
        (let [handoff ((:supervised-placement! authority) (:stop/run-id job) 1)]
          (is (contains? (:placement/unresolved handoff) :lease))
          (is (not= :anomalies.job-control/not-dispatched (anomaly/subtype (fence/read-fence! environment job))))
          (is (true? ((:record-placement-outcome! authority) id :failed)))
          (is (true? (hosted/recover-placement! environment authority handoff))))
        (let [settled ((:supervised-placement! authority) (:stop/run-id job) 1)]
          (is (= :settled (:placement/state settled)))
          (is (contains? (:placement/unresolved settled) :lease)))
        (is (true? (env/placement-deleted? environment acting lease)))
        (is (= :anomalies.job-control/not-dispatched (anomaly/subtype (fence/read-fence! environment job))))))))
