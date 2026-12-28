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
(ns ai.miniforge.job-runner-environment.recovery-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.job-runner-environment.launch :as launch]
   [ai.miniforge.job-runner-environment.placement :as placement]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-runner-environment.supervisor :as supervisor]
   [ai.miniforge.job-runner-environment.session :as session]
   [ai.miniforge.job-runner-environment.fixture :as fixture]
   [ai.miniforge.job-runner-environment.interface :as hosted]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import [java.io StringReader]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} thread-id "12345678-1234-4123-8123-123456789abc")

(def ^{:stratum 0} turn-dir "/work/.miniforge/worker/1-1")

(defn- ^{:stratum 0} authority-for [options]
  (model/hosted-authority (fixture/authority-options options)))

(defn- ^{:stratum 0} launches [commands]
  (filterv :exec/stdin @commands))

(defn- ^{:stratum 0} ready-runner! [options]
  (loop [remaining 3]
    (let [instance (hosted/environment-runner options (StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 10000}"))]
      (if (and (> remaining 1) (anomaly/anomaly? instance))
        (recur (dec remaining))
        instance))))

(deftest ^{:stratum 0} test-supervisor-run-ownership-is-exclusive
  (fixture/with-root
    (fn [root]
      (let [{:keys [environment]} (fixture/runtime root)
            run-id (random-uuid)
            held (promise)
            release (promise)
            owner (future (supervisor/with-run! environment run-id nil
                            #(do (deliver held true) (deref release fixture/deref-wait-ms nil))))]
        (try
          (is (true? (deref held fixture/deref-wait-ms false)))
          (is (= :anomalies.execution-grant/admission-busy
                 (anomaly/subtype (supervisor/with-run! environment run-id 1 (constantly :unexpected)))))
          (finally (deliver release :done)))
        (is (= :done (deref owner fixture/deref-wait-ms nil)))
        (is (= :recovered (supervisor/with-run! environment run-id 1 (constantly :recovered))))))))

(deftest ^{:stratum 0} test-every-authority-gets-the-callers-readiness-wait
  (fixture/with-root
    (fn [root]
      (let [{:keys [options pin]} (fixture/runtime root)
            {:keys [acting request attempt config spend-grant] :as plan} (fixture/plan root (random-uuid) {})
            lease {:lease/tenant-id (:environment/tenant-id request) :lease/run-id (:environment/run-id request)
                   :lease/task-id (:environment/task-id request) :lease/environment-uid (str (random-uuid))
                   :lease/generation 1}
            handoff {:placement/id "fixture" :placement/lease lease
                     :placement/binding (worker/bind acting lease spend-grant config attempt)}
            passed (atom [])]
        (with-redefs [model/hosted-authority (fn [given]
                                               (swap! passed conj (select-keys given [:readiness-wait-ms]))
                                               {:placement-ready? (constantly true) :lease-store-pin! (constantly pin)
                                                :reconcile-launch! (constantly true)})
                      env/pin-lease-controller (fn [environment _] environment)
                      env/active-lease (fn [_ _ held] {:environment/lease held})
                      launch/start-worker! (constantly {:session {}})]
          (doseq [given [{:readiness-wait-ms fixture/readiness-wait-ms} {}]]
            (let [options (merge (dissoc options :readiness-wait-ms) given
                                 {:load-workflow identity :run-placed! (constantly :completed)})]
              (reset! passed [])
              (is (:session (hosted/resume-placement! options plan handoff)))
              (is (= [given given] @passed))
              (reset! passed [])
              (runner/shutdown! (hosted/environment-runner options))
              (is (= [given given] @passed)))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} attach! [root options & [supervised?]]
  (let [authority (authority-for options)
        {:keys [acting request attempt config spend-grant provision-grant] :as plan} (fixture/plan root (random-uuid) {})
        _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
        {:placement/keys [id request]} (if supervised?
                                         ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                                                   {:prompt (:prompt plan) :profile fixture/profile :gateway-url (:gateway-url options)})
                                         ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant)))
        lease (:environment/lease (env/acquire! (:environment options) acting provision-grant request))
        binding (worker/bind acting lease spend-grant config attempt)]
    (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
    (is (:ledger/revision ((:record-launch! authority) binding fixture/profile (:gateway-url options))))
    {:authority authority :plan plan :handoff (some #(when (= id (:placement/id %)) %) ((:pending-placements authority)))}))

(defn- ^{:stratum 1} write-native-session! [environment acting lease]
  (env/write-file! environment acting lease (str turn-dir "/out.jsonl")
                   (str "{\"type\":\"thread.started\",\"thread_id\":\"" thread-id "\"}\n"
                        "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":30,\"output_tokens\":40}}\n")))

(deftest ^{:stratum 1} test-recovery-finishes-retained-outcome-after-release-failure
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands]} (fixture/runtime root)
            id (random-uuid)
            plan (fixture/plan root id {})
            callbacks (atom 0)
            finished (promise)
            release-attempted (promise)
            options (assoc options :load-workflow identity
                           :placement! (fn [& _] plan)
                           :recover-plan! (fn [& _] plan)
                           :run-placed! (fn [& _] (swap! callbacks inc) :completed))
            authority (authority-for options)
            make-runner! #(ready-runner! options)
            initial (make-runner!)]
        (try
          (with-redefs [env/release! (fn [& _]
                                       (deliver release-attempted true)
                                       {:call/outcome :outcome/uncertain})]
            (is (= {:job-runner/run-id id}
                   (runner/start! initial {:launch/run-id id :launch/workflow {:id "fixture" :version "1.0.0"}
                                           :launch/inputs {} :launch/attempt 1 :launch/claim! (constantly true)
                                           :launch/finish! #(deliver finished %)})))
            (is (true? (deref release-attempted 30000 false)))
            (is (empty? (:job-runner/unfinished (runner/shutdown! initial)))))
          (finally (runner/shutdown! initial)))
        (is (not (realized? finished)))
        (is (= :completed (:placement/outcome (first ((:pending-placements authority))))))
        (let [instance (make-runner!)]
          (try
            (is (= {:job-runner/run-id id}
                   (runner/recover! instance {:launch/run-id id :launch/workflow {:id "fixture" :version "1.0.0"}
                                              :launch/inputs {} :launch/recovery-attempt 1
                                              :launch/claim! (constantly true) :launch/finish! #(deliver finished %)})))
            (is (= :completed (deref finished 30000 :timeout)))
            (finally (runner/shutdown! instance))))
        (is (= 1 @callbacks))
        (is (= 1 (count (launches commands))))
        (is (empty? ((:pending-placements authority))))))))

(deftest ^{:stratum 1} test-running-recovery-before-any-placement-was-made
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            id (random-uuid)
            plan (fixture/plan root id {})
            recovered (promise)
            plans (atom [])
            options (assoc options :load-workflow identity
                           :recover-plan! (fn [_ run-id _ _ attempt handoff]
                                            (swap! plans conj [run-id attempt (boolean handoff)])
                                            plan)
                           :run-placed! (constantly :completed))]
        ;; The service claim survived, but the supervisor stopped before
        ;; publishing its placement intent.
        (is (true? (supervisor/with-run! environment id nil (constantly true))))
        (let [instance (ready-runner! options)]
          (try
            (is (= {:job-runner/run-id id}
                   (runner/recover! instance {:launch/run-id id :launch/workflow {:id "fixture" :version "1.0.0"}
                                              :launch/inputs {} :launch/recovery-attempt 1
                                              :launch/claim! (constantly true) :launch/finish! #(deliver recovered %)})))
            (is (= :completed (deref recovered 30000 :timeout)))
            (finally (runner/shutdown! instance))))
        (is (= [[id 1 false] [id 1 true]] @plans))
        (is (= 1 (count (launches commands))))))))

(deftest ^{:stratum 1} test-expired-intent-without-reservation-is-fenced-and-settled
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment commands]} (fixture/runtime root)
            now (atom (Instant/now))
            environment (assoc environment :controller/clock #(deref now))
            options (assoc options :environment environment :load-workflow identity :run-placed! (constantly :completed))
            authority (authority-for options)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt]} (fixture/plan root run-id {})
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            intent ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                             {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})
            tagged (:placement/request intent)
            peer (authority-for options)
            runtime (assoc options :authority peer :recover-plan! (fn [& _] (throw (ex-info "Unexpected plan lookup" {}))))]
        (is (:placement/id intent))
        (is (nil? (env/placement-lease environment acting tagged)))
        (is (false? (env/placement-absent? environment acting tagged)))
        (reset! now (.plusSeconds ^Instant (:environment/expires-at request) 1))
        (is (= :failed (supervisor/recover! runtime (fn [& _] (throw (ex-info "Unexpected session restart" {})))
                                            (partial hosted/recover-placement! environment peer)
                                            (fn [] (throw (ex-info "Workflow unavailable" {}))) run-id {} {} 1)))
        (is (true? (env/placement-absent? environment acting tagged)))
        (is (= {:placement/state :settled :placement/outcome :failed}
               (select-keys ((:supervised-placement! peer) run-id 1) [:placement/state :placement/outcome])))
        (is (empty? ((:pending-placements peer))))
        ;; A worker whose clock still predates expiry must also be refused.
        (let [stale-clock (assoc environment :controller/clock
                                 (constantly (.minusSeconds ^Instant (:environment/expires-at request) 1)))]
          (is (= :anomalies.agent-environment/environment-released
                 (anomaly/subtype (env/acquire! stale-clock acting provision-grant tagged))))
          (is (= :anomalies.agent-environment/environment-released
                 (anomaly/subtype (env/acquire! stale-clock acting provision-grant
                                                (assoc tagged :environment/expires-at (.plusSeconds ^Instant @now 30))))))
          (let [replacement (assoc tagged :environment/placement-id (hash/content-hash :replacement)
                                   :environment/expires-at (.plusSeconds ^Instant @now 30))
                lease (:environment/lease (env/acquire! environment acting provision-grant replacement))]
            (is (= 1 (:lease/generation lease)))
            (is (true? (env/placement-absent? environment acting tagged)))
            (is (= :anomalies.agent-environment/environment-released
                   (anomaly/subtype (env/acquire! stale-clock acting provision-grant tagged))))
            (is (= lease (env/placement-lease environment acting replacement)))
            (is (= :outcome/applied (:call/outcome (env/release! environment acting lease))))
            (let [next-request (assoc request :environment/expires-at (.plusSeconds ^Instant @now 10))
                  next-intent ((:begin-supervised-placement! peer) acting next-request 2 config (:grant/id spend-grant)
                                                                   {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})]
              (is (:placement/id next-intent))
              (swap! now #(.plusSeconds ^Instant % 20))
              (is (= :failed (supervisor/recover! runtime (constantly nil)
                                                  (partial hosted/recover-placement! environment peer)
                                                  (fn [] (throw (ex-info "Workflow unavailable" {}))) run-id {} {} 2)))
              (is (true? (env/placement-absent? environment acting (:placement/request next-intent))))
              (is (= lease (env/placement-lease environment acting replacement))))))
        (is (empty? (launches commands)))))))

(deftest ^{:stratum 1} test-initial-hosted-plan-must-match-the-service-attempt
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands]} (fixture/runtime root)
            id (random-uuid)
            plan (assoc (fixture/plan root id {}) :attempt 2)
            options (assoc options :load-workflow identity :placement! (fn [& _] plan)
                           :recover-plan! (fn [& _] plan) :run-placed! (constantly :completed))
            authority (authority-for options)
            terminal (promise)
            instance (ready-runner! options)]
        (try
          (is (= {:job-runner/run-id id}
                 (runner/start! instance {:launch/run-id id :launch/workflow {:id "fixture" :version "1.0.0"}
                                          :launch/inputs {} :launch/attempt 1 :launch/claim! (constantly true)
                                          :launch/finish! #(deliver terminal %)})))
          (is (= :failed (deref terminal 30000 :timeout)))
          (finally (runner/shutdown! instance)))
        (is (= {:placement/absent? true} ((:supervised-placement! authority) id 2)))
        (is (empty? (launches commands)))))))

(deftest ^{:stratum 1} test-initial-loader-failure-is-terminal-before-placement
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands]} (fixture/runtime root)
            run-id (random-uuid)
            loads (atom 0)
            placement! (fn [& _] (throw (ex-info "Unexpected placement" {})))
            options (assoc options :load-workflow (fn [_] (swap! loads inc) (throw (ex-info "Fixture workflow unavailable" {})))
                           :placement! placement! :recover-plan! placement! :run-placed! placement!)
            authority (authority-for options)
            instance (ready-runner! options)
            terminal (promise)]
        (try
          (is (= {:job-runner/run-id run-id}
                 (runner/start! instance {:launch/run-id run-id :launch/workflow {:id "fixture" :version "1.0.0"}
                                          :launch/inputs {} :launch/attempt 1 :launch/claim! (constantly true)
                                          :launch/finish! #(deliver terminal %)})))
          (is (= :failed (deref terminal 30000 :timeout)))
          (finally (runner/shutdown! instance)))
        (is (= 1 @loads))
        (is (= {:placement/absent? true} ((:supervised-placement! authority) run-id 1)))
        (is (empty? (launches commands)))))))

(deftest ^{:stratum 1} test-expired-reservation-is-reconciled-before-cleanup
  (doseq [[provider-created? retry?] [[false false] [true false] [false true]]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options environment commands provider]} (fixture/runtime root)
              now (atom (Instant/now))
              environment (assoc environment :controller/clock #(deref now) :controller/claim-ttl-ms 1000)
              options (assoc options :environment environment :load-workflow identity :run-placed! (constantly :completed))
              authority (authority-for options)
              run-id (random-uuid)
              {:keys [acting request attempt config spend-grant provision-grant prompt]} (fixture/plan root run-id {})
              _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
              intent ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                               {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})
              tagged (:placement/request intent)
              create-workload? (atom provider-created?)
              interrupted (reify provider/EnvironmentProvider
                            (capabilities [_] (provider/capabilities provider))
                            (probe [_ request] (provider/probe provider request))
                            (provision! [_ target request]
                              (when @create-workload? (provider/provision! provider target request))
                              (throw (ex-info "Fixture host loss" {})))
                            (observe [_ target] (provider/observe provider target))
                            (exec! [_ target command] (provider/exec! provider target command))
                            (write-file! [_ target path contents] (provider/write-file! provider target path contents))
                            (read-file [_ target path] (provider/read-file provider target path))
                            (cancel! [_ target] (provider/cancel! provider target))
                            (deprovision! [_ target] (provider/deprovision! provider target)))]
          (is (thrown? Exception
                       (env/acquire! (assoc environment :controller/provider interrupted) acting provision-grant tagged)))
          (is (nil? (env/placement-lease environment acting tagged)))
          (when retry?
            (swap! now #(.plusSeconds ^Instant % 2))
            (reset! create-workload? true)
            (is (thrown? Exception
                         (env/acquire! (assoc environment :controller/provider interrupted) acting provision-grant tagged)))
            (is (nil? (env/placement-lease environment acting tagged)))
            (is (false? (env/placement-absent? environment acting tagged))))
          (reset! now (.plusSeconds ^Instant (:environment/expires-at request) 1))
          (let [peer (authority-for options)
                runtime (assoc options :authority peer :recover-plan! (fn [& _] (throw (ex-info "Unexpected plan" {}))))]
            (is (= :pending (with-redefs [env/reconcile-expired-placement! (constantly (anomaly/anomaly :unavailable "Provider unavailable" {}))]
                              (supervisor/recover! runtime (constantly nil)
                                                   (fn [_] (throw (ex-info "Cleanup before reconciliation" {})))
                                                   (constantly :fixture) run-id {} {} 1))))
            (is (= :failed (supervisor/recover! runtime (fn [& _] (throw (ex-info "Unexpected session restart" {})))
                                                (partial hosted/recover-placement! environment peer)
                                                (fn [] (throw (ex-info "Workflow unavailable" {}))) run-id {} {} 1)))
            (is (= {:placement/state :settled :placement/outcome :failed}
                   (select-keys ((:supervised-placement! peer) run-id 1) [:placement/state :placement/outcome])))
            (if @create-workload?
              (is (true? (env/placement-deleted? environment acting (env/placement-lease environment acting tagged))))
              (do
                (is (true? (env/placement-absent? environment acting tagged)))
                (is (= :anomalies.agent-environment/environment-released
                       (anomaly/subtype
                        (env/acquire! (assoc environment :controller/clock
                                             (constantly (.minusSeconds ^Instant (:environment/expires-at request) 1)))
                                      acting provision-grant tagged))))))
            (is (empty? ((:pending-placements peer)))))
          (is (empty? (launches commands))))))))

(deftest ^{:stratum 1} test-failed-expired-abandonment-write-defers-settlement
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            now (atom (Instant/now))
            environment (assoc environment :controller/clock #(deref now))
            options (assoc options :environment environment :load-workflow identity :run-placed! (constantly :completed))
            authority (authority-for options)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt]} (fixture/plan root run-id {})
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            intent ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                             {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})
            tagged (:placement/request intent)
            empty-provider (env/fake-provider {:fake/fail-step :step/namespace})
            runtime (assoc options :authority authority :recover-plan! (fn [& _] (throw (ex-info "Unexpected plan" {}))))
            cleanup! (partial hosted/recover-placement! environment authority)
            recover! #(supervisor/recover! runtime (constantly nil) cleanup!
                                           (fn [] (throw (ex-info "Workflow unavailable" {}))) run-id {} {} 1)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture abandonment publication interrupted" {})]
        (is (anomaly/anomaly? (env/acquire! (assoc environment :controller/provider empty-provider) acting provision-grant tagged)))
        (is (true? (env/placement-absent? environment acting tagged)))
        (reset! now (.plusSeconds ^Instant (:environment/expires-at request) 1))
        (is (= :pending (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                                  (if (str/includes? (String. ^bytes bytes "UTF-8")
                                                                                     ":entry/abandoned-placements")
                                                                    (do (reset! lost? true) outage)
                                                                    (publish! tmp bytes place!)))]
                          (recover!))))
        (is @lost?)
        (is (not= :settled (:placement/state ((:supervised-placement! authority) run-id 1))))
        (is (= :failed (recover!)))
        (is (= :settled (:placement/state ((:supervised-placement! authority) run-id 1))))
        (is (= :anomalies.agent-environment/environment-released
               (anomaly/subtype
                (env/acquire! (assoc environment :controller/clock
                                     (constantly (.minusSeconds ^Instant (:environment/expires-at request) 1)))
                              acting provision-grant tagged))))))))

(deftest ^{:stratum 1} test-interrupted-launch-publication-reconciles-before-native-recovery
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment commands]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            authority (authority-for options)
            run-id (random-uuid)
            {:keys [acting request attempt config spend-grant provision-grant prompt] :as plan} (fixture/plan root run-id {})
            _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
            intent ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                             {:prompt prompt :profile fixture/profile :gateway-url (:gateway-url options)})
            lease (:environment/lease (env/acquire! environment acting provision-grant (:placement/request intent)))
            binding (worker/bind acting lease spend-grant config attempt)
            id (:placement/id intent)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture launch publication interrupted" {})]
        (is (:ledger/revision ((:record-placement-lease! authority) id lease binding)))
        (is (false? ((:reconcile-launch! authority) binding fixture/profile (:gateway-url options))))
        (is (false? ((:launch-recorded? authority) binding)))
        (is (anomaly/anomaly?
             (with-redefs [durability/publish-bytes! (fn [tmp bytes place!]
                                                       (cond
                                                         @lost? outage
                                                         (str/includes? (String. ^bytes bytes "UTF-8") ":launch/state")
                                                         (do (publish! tmp bytes place!) (reset! lost? true) outage)
                                                         :else (publish! tmp bytes place!)))]
               ((:record-launch! authority) binding fixture/profile (:gateway-url options)))))
        (is @lost?)
        (is (empty? (launches commands)))
        (let [peer (authority-for options)
              runtime (assoc options :authority peer :recover-plan! (fn [& _] plan))]
          (is (anomaly/anomaly? ((:reconcile-launch! peer) binding fixture/profile "https://other.invalid")))
          (is (anomaly/anomaly? ((:launch-recorded? peer) binding)))
          (is (= :completed (supervisor/recover! runtime (partial hosted/resume-placement! options)
                                                 (partial hosted/recover-placement! environment peer)
                                                 (constantly :fixture) run-id {} {} 1)))
          (is (= 1 (count (launches commands))))
          (is (= :settled (:placement/state ((:supervised-placement! peer) run-id 1)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-fresh-supervisor-reconciles-and-renews-before-continuation
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            now (atom (Instant/now))
            options (assoc options :environment (assoc environment :controller/clock #(deref now))
                           :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting spend-grant]} plan
            {:placement/keys [id lease binding]} handoff
            started (hosted/resume-placement! options plan handoff)
            first-token (str/trim (:exec/stdin (first (launches commands))))
            digest (:placement/credential-id (first ((:pending-placements authority))))]
        (is (= 1 (:session/turn (:session started))))
        (is (= 1 (count (launches commands))))
        (is (= :anomalies.agent-worker/native-session-unknown
               (anomaly/subtype (worker/send-input! (:worker-controller started) acting spend-grant (:session started) "No session yet"))))
        (is (= :state/completed (:status/state (worker/inspect (:worker-controller started) acting (:session started)))))
        (is (true? ((:with-worker-record! authority) id binding
                                                     (fn [record persist!]
                                                       (persist! (assoc record :record/turn-starting? true
                                                                        :record/uncertain-turn {:turn/number 2 :turn/text-digest (hash/content-hash "Finish the fixture")}))))))
        (is (= :anomalies.agent-worker/native-session-unknown
               (anomaly/subtype (worker/send-input! (:worker-controller started) acting spend-grant (:session started) "Finish the fixture"))))
        (is (= :anomalies.agent-worker/turn-uncertain
               (anomaly/subtype (worker/inspect (:worker-controller started) acting (:session started)))))
        (write-native-session! (:environment options) acting lease)
        (let [peer-options (update options :environment assoc :controller/ledger (env/file-ledger (str root "/leases"))
                                   :controller/id (random-uuid))
              peer (authority-for peer-options)
              recovered (hosted/resume-placement! peer-options plan (first ((:pending-placements peer))))
              initial (:session recovered)
              wc (:worker-controller recovered)
              input "fixture context"
              effect-id (fixture/approve! root authority acting binding input)]
          (is (= (:session started) initial))
          (is (= 1 (count (launches commands))))
          (is (nil? (hosted/resume-placement! options (assoc-in plan [:config :config/model] "changed") handoff)))
          (is (nil? (hosted/resume-placement! (assoc options :gateway-url "https://other.fixture.invalid/v1") plan handoff)))
          (is (nil? (hosted/resume-placement! options plan (update-in handoff [:placement/lease :lease/generation] inc))))
          (let [unreadable (anomaly/sub-anomaly :unavailable :anomalies.worker-model/readiness-settings-invalid "fixture" {})]
            (with-redefs [model/hosted-authority (constantly unreadable)]
              (is (= unreadable (hosted/resume-placement! options plan handoff)))))
          (is (= {:usage/status :usage/partial :usage/input-tokens 30 :usage/output-tokens 40 :usage/cost-usd nil}
                 (worker/usage wc acting initial)))
          (swap! now #(.plusSeconds ^Instant % 30))
          (is (= digest (:credential/id ((:renew-credential! recovered) digest))))
          (swap! now #(.plusSeconds ^Instant % 35))
          (is (= effect-id (:model/effect-id ((:prepare! peer) first-token fixture/profile input))))
          (is (= :anomalies.agent-worker/turn-uncertain (anomaly/subtype (worker/inspect wc acting initial))))
          (is (= :anomalies.agent-worker/turn-uncertain (anomaly/subtype (worker/send-input! wc acting spend-grant initial "Different text"))))
          (let [next (worker/send-input! wc acting spend-grant initial "Finish the fixture")
                token (str/trim (:exec/stdin (last (launches commands))))
                updated (first ((:pending-placements peer)))]
            (is (= 2 (:session/turn next)))
            (is (= thread-id (:session/native-id next)))
            (is (= 2 (count (launches commands))))
            (is (str/includes? (last (:exec/argv (last (launches commands)))) (str "'resume' '" thread-id "' '-'")))
            (is (not= first-token token))
            (is (= #{(hash/content-hash token)} (:placement/renewal-ids updated)))
            (is (= (hash/content-hash token) (:credential/id ((:renew-credential! recovered)))))
            (let [restarted (hosted/resume-placement! peer-options plan updated)]
              (is (= next (:session restarted)))
              (is (= next (worker/send-input! (:worker-controller restarted) acting spend-grant initial "Finish the fixture")))
              (is (= 2 (count (launches commands))))
              (swap! now #(.plusSeconds ^Instant % 26))
              (is (anomaly/anomaly? ((:renew-credential! restarted) digest)))
              (is (not (anomaly/anomaly? (grant/revoke-stored! root (:grant/id spend-grant) :revocation/operator @now))))
              (is (anomaly/anomaly? ((:renew-credential! restarted) (hash/content-hash token))))
              (let [wc (:worker-controller restarted)
                    refused (worker/send-input! wc acting spend-grant next "A revoked grant cannot launch")]
                (is (= :anomalies.agent-worker/worker-preflight-failed (anomaly/subtype refused)))
                (is (not (true? (get-in refused [:anomaly/data :call/may-still-run?]))))
                (is (= :state/completed (:status/state (worker/inspect wc acting next))))
                (is (= 2 (count (launches commands)))))
              (is (not (str/includes? (pr-str (fixture/ledger-entries root)) token)))
              (let [record ((:with-worker-record! peer) id binding (fn [retained _] retained))
                    encoded (pr-str record)]
                (is (not (str/includes? encoded token)))
                (is (not (str/includes? encoded first-token)))
                (is (not (str/includes? encoded (:prompt plan))))
                (is (not (str/includes? encoded "Finish the fixture"))))
              (is (hosted/recover-placement! (:environment options) peer updated))
              (is (anomaly/anomaly? ((:renew-credential! restarted) digest)))
              (is (empty? ((:pending-placements peer))))
              (is (nil? (:model/effect-id ((:prepare! peer) token fixture/profile input)))))))))))

(deftest ^{:stratum 2} test-reconcile-launch-after-host-loss-before-session-publication
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting config prompt]} plan
            {:placement/keys [id lease binding]} handoff
            identity {:submission/binding binding :submission/config config :submission/prompt-digest (hash/content-hash prompt)}
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)]
        (is (true? ((:with-worker-record! authority) id binding
                                                     (fn [_ persist!] (persist! {:record/submission identity :record/result nil})))))
        (env/write-file! environment acting lease (str turn-dir "/owner") (hash/content-hash {:binding binding :text prompt}))
        (env/write-file! environment acting lease (str turn-dir "/credential-id") (:credential/id credential))
        (env/write-file! environment acting lease (str turn-dir "/launch/pid") (str fixture/pid "\n"))
        (let [peer (authority-for options)
              recovered (hosted/resume-placement! options plan (first ((:pending-placements peer))))]
          (is (= (str turn-dir "#" fixture/pid) (get-in recovered [:session :session/process-ref])))
          (is (empty? (launches commands)))
          (is (= (:credential/id credential) (get-in recovered [:session :session/credential-id])))
          (is (= (:credential/id credential) (:credential/id ((:renew-credential! recovered)))))
          (is (= (:session recovered) (:session (hosted/resume-placement! options plan handoff))))
          (is (hosted/recover-placement! environment peer handoff)))))))

(deftest ^{:stratum 2} test-worker-record-recovers-interrupted-publication
  (doseq [record-written? [false true]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options]} (fixture/runtime root)
              {:keys [authority plan handoff]} (attach! root options)
              {:placement/keys [id binding]} handoff
              record {:record/submission {:submission/binding binding :submission/config (:config plan)
                                          :submission/prompt-digest (hash/content-hash (:prompt plan))}
                      :record/result nil}
              publish! durability/publish-bytes!
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture publication interrupted" {})
              target (if record-written? ":publication/committed-revision" ":record/submission")
              failed (with-redefs [durability/publish-bytes!
                                   (fn [tmp bytes place!]
                                     (cond
                                       @lost? outage
                                       (str/includes? (String. ^bytes bytes "UTF-8") target)
                                       (do (reset! lost? true) outage)
                                       :else (publish! tmp bytes place!)))]
                       ((:with-worker-record! authority) id binding (fn [_ persist!] (persist! record))))
              peer (authority-for options)]
          (is @lost?)
          (is (anomaly/anomaly? failed))
          (is (true? ((:with-worker-record! peer) id binding
                                                  (fn [retained persist!]
                                                    (is (= (when record-written? record) retained))
                                                    (persist! record)))))
          (is (= record ((:with-worker-record! peer) id binding (fn [retained _] retained)))))))))

(deftest ^{:stratum 2} test-interrupted-credential-renewal-can-be-withdrawn
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            {:keys [authority plan handoff]} (attach! root options)
            {:placement/keys [id binding]} handoff
            acting (:acting plan)
            credential ((:issue-turn-credential! authority) id acting binding fixture/profile)
            digest (:credential/id credential)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture renewal interrupted" {})]
        (is (string? digest))
        (is (anomaly/anomaly?
             (with-redefs [durability/publish-bytes!
                           (fn [tmp bytes place!]
                             (cond
                               @lost? outage
                               (str/includes? (String. ^bytes bytes "UTF-8") ":credential/expires-at")
                               (do (publish! tmp bytes place!) (reset! lost? true) outage)
                               :else (publish! tmp bytes place!)))]
               ((:renew-placement-credential! authority) id acting binding fixture/profile digest))))
        (is @lost?)
        (let [peer (authority-for options)]
          (is (hosted/recover-placement! (:environment options) peer handoff))
          (is (empty? ((:pending-placements peer))))
          (is (anomaly/anomaly? ((:renew-placement-credential! peer) id acting binding fixture/profile digest))))))))

(deftest ^{:stratum 2} test-credential-withdrawal-reads-only-the-placements-own-slots
  (fixture/with-root
    (fn [root]
      (let [{:keys [options]} (fixture/runtime root)
            {:keys [authority plan handoff]} (attach! root options)
            {:placement/keys [id binding]} handoff
            acting (:acting plan)
            issue! #((:issue-turn-credential! authority) id acting binding fixture/profile)
            initial (issue!)
            publish! durability/publish-bytes!
            lost? (atom false)
            outage (anomaly/anomaly :unavailable "fixture renewal slot interrupted" {})
            failed (with-redefs [durability/publish-bytes!
                                 (fn [tmp bytes place!]
                                   (cond
                                     @lost? outage
                                     (str/includes? (String. ^bytes bytes "UTF-8") ":placement/credential-id")
                                     (do (reset! lost? true) outage)
                                     :else (publish! tmp bytes place!)))]
                     (issue!))
            renewed (issue!)
            other (attach! root options)
            other-id (get-in other [:handoff :placement/id])
            other-binding (get-in other [:handoff :placement/binding])
            worker-record {:record/submission {:submission/binding other-binding :submission/config (:config (:plan other))
                                               :submission/prompt-digest (hash/content-hash (:prompt (:plan other)))}
                           :record/result nil}]
        (is @lost?)
        (is (anomaly/anomaly? failed))
        (is (string? (:credential/id initial)))
        (is (string? (:credential/id renewed)))
        (is (true? ((:with-worker-record! (:authority other)) other-id other-binding (fn [_ persist!] (persist! worker-record)))))
        (let [directory (io/file (grant/model-control-directory {:store/directory root}) "placements")
              corrupt (some (fn [file]
                              (when (and (.isFile file) (str/ends-with? (.getName file) ".edn")
                                         (str/includes? (slurp file) ":record/submission")) file))
                            (file-seq directory))]
          (is (some? corrupt))
          (spit corrupt "fixture corrupt record")
          (is (anomaly/anomaly? ((:pending-placements authority))))
          (is (= {:placement/credential-id (:credential/id initial)
                  :placement/renewal-ids #{(:credential/id renewed)}}
                 ((:close-placement! authority) (:placement/id handoff))))
          (is (hosted/recover-placement! (:environment options) authority handoff)))))))

(deftest ^{:stratum 2} test-concurrent-supervisors-share-one-native-start
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            entered (promise)
            release (promise)
            compose model/hosted-authority]
        ;; Pause after the durable worker claim and before credential issuance,
        ;; outside the underlying file-ledger publication locks.
        (with-redefs [model/hosted-authority
                      (fn [settings]
                        (let [built (compose settings)
                              issue! (:issue-turn-credential! built)]
                          (assoc built :issue-turn-credential!
                                 (fn [& args]
                                   (deliver entered true)
                                   (when (deref release fixture/deref-wait-ms false) (apply issue! args))))))]
          (let [winner (future (hosted/resume-placement! options plan handoff))]
            (try
              (is (true? (deref entered fixture/deref-wait-ms false)))
              (let [loser (future (hosted/resume-placement! options plan handoff))]
                (try
                  (is (= :anomalies.execution-grant/admission-busy
                         (anomaly/subtype (deref loser fixture/deref-wait-ms nil))))
                  (finally (future-cancel loser))))
              (is (empty? (launches commands)))
              (finally (deliver release true)))
            (let [started (deref winner fixture/deref-wait-ms nil)
                  _ (when-not (realized? winner) (future-cancel winner))
                  recovered (hosted/resume-placement! options plan handoff)]
              (is (= 1 (:session/turn (:session started))))
              (is (= (:session started) (:session recovered)))
              (is (= 1 (count (launches commands))))
              (is (hosted/recover-placement! (:environment options) authority handoff)))))))))

(deftest ^{:stratum 2} test-business-acceptance-checks-the-latest-native-turn
  (doseq [completed? [true false]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options environment]} (fixture/runtime root
                                                             (fn [command answer]
                                                               (let [script (last (:exec/argv command))]
                                                                 (if (and (not completed?) (str/includes? script "1-2") (str/includes? script "if live; then"))
                                                                   (assoc answer :exec/stdout "1\n") answer))))
              admitted (atom nil)
              authority (authority-for options)
              _ (is (some true? (repeatedly 3 (:placement-ready? authority))))
              pinned (env/pin-lease-controller environment ((:lease-store-pin! authority)))
              runtime (assoc options :environment pinned :authority (authority-for (assoc options :environment pinned))
                             :placement! (fn [_ id _ resources] (reset! admitted (fixture/plan root id resources)))
                             :run-placed! (fn [_ _ _ {:keys [acting lease worker-controller session]}]
                                            (write-native-session! pinned acting lease)
                                            (is (= 2 (:session/turn (worker/send-input! worker-controller acting (:spend-grant @admitted) session "Continue"))))
                                            :completed))]
          (is (= (if completed? :completed :failed)
                 (placement/run-workflow! runtime :fixture (random-uuid) {} {})))
          (is (empty? ((:pending-placements (:authority runtime))))))))))

(deftest ^{:stratum 2} test-claimed-retry-renews-the-credential-of-the-original-process
  (fixture/with-root
    (fn [root]
      (let [attempts (atom 0)
            {:keys [options commands environment]}
            (fixture/runtime root (fn [command answer]
                                    (if (:exec/stdin command)
                                      (if (= 1 (swap! attempts inc))
                                        (anomaly/anomaly :unavailable "fixture lost launch reply" {})
                                        (assoc answer :exec/stdout (str fixture/pid " claimed\n")))
                                      answer)))
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting prompt]} plan
            {:placement/keys [id lease binding]} handoff]
        (let [compose model/hosted-authority
              denied (with-redefs [model/hosted-authority
                                   (fn [settings]
                                     (assoc (compose settings) :issue-turn-credential!
                                            (constantly (anomaly/anomaly :unavailable "fixture credential issuer unavailable" {}))))]
                       (hosted/resume-placement! options plan handoff))]
          (is (= :anomalies.agent-worker/worker-preflight-failed (anomaly/subtype denied)))
          (is (true? (get-in denied [:anomaly/data :call/retryable-before-dispatch?])))
          (is (empty? (launches commands))))
        (let [lost (hosted/resume-placement! options plan handoff)]
          (is (true? (get-in lost [:anomaly/data :call/may-still-run?])))
          (is (true? (get-in ((:with-worker-record! authority) id binding (fn [record _] record))
                             [:record/result :anomaly/data :call/may-still-run?]))))
        (let [first-token (str/trim (:exec/stdin (first (launches commands))))
              first-digest (hash/content-hash first-token)]
          ;; The first command claimed the turn, but its PID was not yet
          ;; readable when recovery and a second launch checked the directory.
          (env/write-file! environment acting lease (str turn-dir "/owner") (hash/content-hash {:binding binding :text prompt}))
          (env/write-file! environment acting lease (str turn-dir "/credential-id") first-digest)
          (let [recovered (hosted/resume-placement! options plan handoff)
                second-token (str/trim (:exec/stdin (last (launches commands))))
                digest (get-in recovered [:session :session/credential-id])]
            (is (= 2 (count (launches commands))))
            (is (not= first-token second-token))
            (is (= first-digest digest))
            (is (= first-digest (:credential/id ((:renew-credential! recovered)))))
            (is (= first-digest (:credential/id ((:renew-credential! (hosted/resume-placement! options plan handoff))))))
            (is (= #{(hash/content-hash second-token)} (:placement/renewal-ids (first ((:pending-placements authority))))))
            (is (hosted/recover-placement! environment authority handoff))))))))

(deftest ^{:stratum 2} test-runner-automatically-reenters-and-settles-an-interrupted-run
  (fixture/with-root
    (fn [root]
      (let [{:keys [options commands environment]} (fixture/runtime root)
            original (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root original true)
            run-id (get-in plan [:request :environment/run-id])
            started (supervisor/with-run! environment run-id nil #(hosted/resume-placement! original plan handoff))
            observed (atom [])
            peer-options (-> original
                             (assoc :recover-plan! (fn [_ _ _ _ _ _] plan)
                                    :run-placed! (fn [_ id _ session]
                                                   (swap! observed conj [id (:session session)])
                                                   :completed))
                             (assoc :environment (assoc environment :controller/id (random-uuid)
                                                        :controller/ledger (env/file-ledger (str root "/leases")))))
            peer (authority-for peer-options)
            claim-count (atom 0)
            launch! (fn [instance]
                      (let [result (promise)]
                        (is (= {:job-runner/run-id run-id}
                               (runner/recover! instance {:launch/run-id run-id
                                                          :launch/workflow {:id "fixture" :version "1.0.0"}
                                                          :launch/inputs {} :launch/recovery-attempt 1
                                                          :launch/claim! #(swap! claim-count inc)
                                                          :launch/finish! #(deliver result %)})))
                        result))
            make-runner! #(ready-runner! peer-options)]
        (is (:session started))
        (is (= 1 (count (launches commands))))
        (let [instance (make-runner!)]
          (try
            (is (= :completed (deref (launch! instance) 30000 :timeout)))
            (finally (runner/shutdown! instance))))
        (is (= [[run-id (:session started)]] @observed))
        (is (= 1 (count (launches commands))))
        (is (empty? ((:pending-placements authority))))
        (is (= {:placement/state :settled :placement/outcome :completed}
               (select-keys ((:supervised-placement! peer) run-id 1) [:placement/state :placement/outcome])))
        ;; An acknowledgment of the final service write may also have been lost.
        (let [instance (ready-runner! (assoc peer-options :load-workflow
                                             (fn [_] (throw (ex-info "Workflow unavailable on restart" {})))))]
          (try
            (is (= :completed (deref (launch! instance) 30000 :timeout)))
            (finally (runner/shutdown! instance))))
        (is (= 2 @claim-count))
        (is (= 1 (count @observed)))
        (is (= 1 (count (launches commands))))))))

(deftest ^{:stratum 2} test-supervised-workflow-renews-the-actual-active-bearer
  (fixture/with-root
    (fn [root]
      (let [block-inspection? (atom false)
            inspecting (promise)
            release-inspection (promise)
            answer! (fn [command answer]
                      (when (and @block-inspection? (str/includes? (last (:exec/argv command)) "if live; then"))
                        (deliver inspecting true)
                        (deref release-inspection 15000 nil))
                      answer)
            {:keys [options commands environment]} (fixture/runtime root answer!)
            now (atom (Instant/now))
            initial @now
            options (assoc options :environment (assoc environment :controller/clock #(deref now))
                           :credential-ttl-seconds 6 :load-workflow identity :run-placed! (constantly :failed))
            {:keys [authority plan handoff]} (attach! root options)
            started (hosted/resume-placement! options plan handoff)
            token (str/trim (:exec/stdin (first (launches commands))))
            digest (hash/content-hash token)
            input "fixture renewal"
            effect-id (fixture/approve! root authority (:acting plan) (:placement/binding handoff) input)
            expiry (fn [] (some #(when (= digest (second (:ledger/key %)))
                                   (get-in % [:ledger/entry :credential/expires-at]))
                                (fixture/ledger-entries root)))
            renewed? #(when-let [at (expiry)] (.isAfter ^Instant at (.plusSeconds ^Instant initial 11)))
            workflow! (fn [& _]
                        (is (= (.plusSeconds ^Instant initial 11) (expiry)))
                        (reset! block-inspection? true)
                        (let [inspection (future (worker/inspect (:worker-controller started) (:acting plan) (:session started)))]
                          (try
                            (is (true? (deref inspecting fixture/deref-wait-ms false)))
                            (swap! now #(.plusSeconds ^Instant % 3))
                            (let [deadline (+ (System/nanoTime) 12000000000)]
                              (loop []
                                (when (and (not (renewed?)) (< (System/nanoTime) deadline))
                                  (Thread/sleep 50)
                                  (recur))))
                            (is (true? (renewed?)))
                            (is (not (realized? inspection)))
                            (swap! now #(.plusSeconds ^Instant % 4))
                            (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input))))
                            (finally (reset! block-inspection? false) (deliver release-inspection true)))
                          (is (= :state/completed (:status/state (deref inspection fixture/deref-wait-ms nil)))))
                        :failed)]
        (try
          (is (:session started))
          (swap! now #(.plusSeconds ^Instant % 5))
          (is (= :failed (session/execute! (assoc options :run-placed! workflow!) plan started :fixture
                                           (get-in plan [:request :environment/run-id]) {})))
          (is (= 1 (count (launches commands))))
          (finally (is (hosted/recover-placement! (:environment options) authority handoff))))))))

(deftest ^{:stratum 2} test-second-turn-renews-at-delayed-acknowledgment
  (fixture/with-root
    (fn [root]
      (let [now (atom (Instant/now))
            initial @now
            launches-seen (atom 0)
            {:keys [options commands environment]} (fixture/runtime root
                                                                    (fn [command answer]
                                                                      (when (and (:exec/stdin command) (= 2 (swap! launches-seen inc)))
                                                                        (swap! now #(.plusSeconds ^Instant % 5)))
                                                                      answer))
            environment (assoc environment :controller/clock #(deref now))
            options (assoc options :environment environment :credential-ttl-seconds 6
                           :load-workflow identity :run-placed! (constantly :failed))
            {:keys [authority plan handoff]} (attach! root options)
            {:keys [acting spend-grant]} plan
            started (hosted/resume-placement! options plan handoff)
            input "second turn fixture"
            effect-id (fixture/approve! root authority acting (:placement/binding handoff) input)
            workflow! (fn [& _]
                        (write-native-session! environment acting (:lease started))
                        (let [next (worker/send-input! (:worker-controller started) acting spend-grant (:session started) "Continue")
                              token (str/trim (:exec/stdin (last (launches commands))))
                              digest (hash/content-hash token)
                              expiry (some #(when (= digest (second (:ledger/key %)))
                                              (get-in % [:ledger/entry :credential/expires-at]))
                                           (fixture/ledger-entries root))]
                          (is (= 2 (:session/turn next)))
                          (is (= digest (:session/credential-id next)))
                          (is (= (.plusSeconds ^Instant initial 11) expiry))
                          (swap! now #(.plusSeconds ^Instant % 2))
                          (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input)))))
                        :failed)]
        (try
          (is (= :failed (session/execute! (assoc options :run-placed! workflow!) plan started :fixture
                                           (get-in plan [:request :environment/run-id]) {})))
          (is (= 2 (count (launches commands))))
          (finally (is (hosted/recover-placement! environment authority handoff))))))))

(deftest ^{:stratum 2} test-renewal-continues-during-final-native-inspection
  (fixture/with-root
    (fn [root]
      (let [now (atom (Instant/now))
            initial @now
            on-final (atom nil)
            {:keys [options commands environment]} (fixture/runtime root
                                                                    (fn [command answer]
                                                                      (when (str/includes? (last (:exec/argv command)) "if live; then")
                                                                        (when-let [verify! (first (reset-vals! on-final nil))]
                                                                          (verify!)))
                                                                      answer))
            environment (assoc environment :controller/clock #(deref now))
            options (assoc options :environment environment :credential-ttl-seconds 6
                           :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options)
            started (hosted/resume-placement! options plan handoff)
            token (str/trim (:exec/stdin (first (launches commands))))
            digest (hash/content-hash token)
            input "final inspection fixture"
            effect-id (fixture/approve! root authority (:acting plan) (:placement/binding handoff) input)
            expiry (fn [] (some #(when (= digest (second (:ledger/key %)))
                                   (get-in % [:ledger/entry :credential/expires-at]))
                                (fixture/ledger-entries root)))
            renewed? #(when-let [at (expiry)] (.isAfter ^Instant at (.plusSeconds ^Instant initial 6)))
            verify! (fn []
                      (swap! now #(.plusSeconds ^Instant % 3))
                      (let [deadline (+ (System/nanoTime) 12000000000)]
                        (loop []
                          (when (and (not (renewed?)) (< (System/nanoTime) deadline))
                            (Thread/sleep 50)
                            (recur))))
                      (is (true? (renewed?)))
                      (swap! now #(.plusSeconds ^Instant % 4))
                      (is (= effect-id (:model/effect-id ((:prepare! authority) token fixture/profile input)))))
            workflow! (fn [& _] (reset! on-final verify!) :completed)]
        (try
          (is (= :completed (session/execute! (assoc options :run-placed! workflow!) plan started :fixture
                                              (get-in plan [:request :environment/run-id]) {})))
          (is (nil? @on-final))
          (finally (is (hosted/recover-placement! environment authority handoff))))))))

(deftest ^{:stratum 2} test-interrupted-exit-records-cancellation-with-blocked-renewal
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options true)
            run-id (get-in plan [:request :environment/run-id])
            original (hosted/resume-placement! options plan handoff)
            renewing (promise)
            release-renewal (promise)
            renewal-exited (promise)
            calls (atom 0)
            started (assoc original :renew-credential!
                           (fn []
                             (when (> (swap! calls inc) 1)
                               (deliver renewing true)
                               (try (deref release-renewal 15000 nil)
                                    (finally (deliver renewal-exited true))))))
            runtime (assoc options :authority authority :credential-ttl-seconds 1
                           :recover-plan! (fn [& _] plan)
                           :run-placed! (fn [& _]
                                          (is (true? (deref renewing fixture/deref-wait-ms false)))
                                          (.interrupt (Thread/currentThread))
                                          :cancelled))
            cleanup! (partial hosted/recover-placement! environment authority)
            result (try
                     (let [outcome (supervisor/recover! runtime (constantly started) cleanup!
                                                        (constantly :fixture) run-id {} {} 1)]
                       [outcome (.isInterrupted (Thread/currentThread))])
                     (finally (Thread/interrupted) (deliver release-renewal true)))]
        (is (:session original))
        (is (= [:cancelled true] result))
        (is (true? (deref renewal-exited fixture/deref-wait-ms false)))
        (is (= {:placement/state :settled :placement/outcome :cancelled}
               (select-keys ((:supervised-placement! authority) run-id 1) [:placement/state :placement/outcome])))))))

(deftest ^{:stratum 2} test-unknown-native-outcome-remains-pending
  (fixture/with-root
    (fn [root]
      (let [{:keys [options environment]} (fixture/runtime root)
            options (assoc options :load-workflow identity :run-placed! (constantly :completed))
            {:keys [authority plan handoff]} (attach! root options true)
            run-id (get-in plan [:request :environment/run-id])
            started (hosted/resume-placement! options plan handoff)
            runtime (assoc options :authority authority :recover-plan! (fn [& _] plan))
            cleanup! (partial hosted/recover-placement! environment authority)]
        (is (:session started))
        (doseq [state [:state/unknown :state/running]]
          (is (= :pending (with-redefs [worker/inspect (constantly {:status/state state})]
                            (supervisor/recover! runtime (constantly started) cleanup!
                                                 (constantly :fixture) run-id {} {} 1))))
          (is (nil? (:placement/outcome ((:supervised-placement! authority) run-id 1)))))
        (is (= :completed (supervisor/recover! runtime (constantly started) cleanup!
                                               (constantly :fixture) run-id {} {} 1)))
        (is (= :settled (:placement/state ((:supervised-placement! authority) run-id 1))))))))

(deftest ^{:stratum 2} test-unacknowledged-intent-does-not-block-other-runs
  (doseq [index-lost? [true false]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options environment]} (fixture/runtime root)
              options (assoc options :load-workflow identity :run-placed! (constantly :completed))
              {:keys [authority plan handoff]} (attach! root options true)
              first-id (get-in plan [:request :environment/run-id])
              _ (is (true? ((:record-placement-outcome! authority) (:placement/id handoff) :failed)))
              second-id (random-uuid)
              second-plan (fixture/plan root second-id {})
              {:keys [acting request attempt config spend-grant]} second-plan
              publish! durability/publish-bytes!
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture intent publication interrupted" {})
              marker (if index-lost? ":worker-model/supervised-placement" ":worker-model/placement ")
              failed (with-redefs [durability/publish-bytes!
                                   (fn [tmp bytes place!]
                                     (let [encoded (String. ^bytes bytes "UTF-8")]
                                       (cond
                                         @lost? outage
                                         (and (str/includes? encoded marker) (str/includes? encoded ":placement/acting"))
                                         (do (reset! lost? true) outage)
                                         :else (publish! tmp bytes place!))))]
                       ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                                                 {:prompt (:prompt second-plan) :profile fixture/profile :gateway-url (:gateway-url options)}))
              peer (authority-for options)]
          (is @lost?)
          (is (anomaly/anomaly? failed))
          (is (= (:placement/id handoff)
                 (:placement/id
                  (with-redefs [ledger/entries (fn [& _] (throw (ex-info "Unexpected ledger enumeration" {})))]
                    ((:supervised-placement! peer) first-id 1)))))
          (when index-lost?
            (is (= {:placement/lookup-required? true} ((:supervised-placement! peer) second-id 1))))
          (let [runtime (assoc options :authority peer :recover-plan! (fn [& _] (throw (ex-info "Unexpected plan lookup" {}))))]
            (is (= :failed (supervisor/recover! runtime (fn [& _] (throw (ex-info "Unexpected session restart" {})))
                                                (partial hosted/recover-placement! environment peer)
                                                (fn [] (throw (ex-info "Workflow unavailable" {}))) first-id {} {} 1))))
          (is (= {:placement/absent? true} ((:supervised-placement! peer) (random-uuid) 1)))
          (is (anomaly/anomaly?
               ((:begin-supervised-placement! peer) acting request attempt config (:grant/id spend-grant)
                                                    {:prompt "changed prompt" :profile fixture/profile :gateway-url (:gateway-url options)})))
          (let [runtime (assoc options :authority peer :recover-plan! (fn [& _] second-plan))]
            (is (= :completed (supervisor/recover! runtime (fn [& _] (throw (ex-info "Unexpected session restart" {})))
                                                   (partial hosted/recover-placement! environment peer)
                                                   (constantly :fixture) second-id {} {} 1)))
            (is (= {:placement/state :settled :placement/outcome :completed}
                   (select-keys ((:supervised-placement! peer) second-id 1)
                                [:placement/state :placement/outcome]))))
          (is (empty? ((:pending-placements peer)))))))))

(deftest ^{:stratum 2} test-interrupted-terminal-outcome-survives-lease-expiry
  (doseq [outcome [:completed :cancelled]]
    (fixture/with-root
      (fn [root]
        (let [{:keys [options environment]} (fixture/runtime root)
              now (atom (Instant/now))
              options (assoc options :environment (assoc environment :controller/clock #(deref now))
                             :load-workflow identity :run-placed! (constantly :completed))
              {:keys [authority plan handoff]} (attach! root options true)
              id (:placement/id handoff)
              run-id (get-in plan [:request :environment/run-id])
              publish! durability/publish-bytes!
              lost? (atom false)
              outage (anomaly/anomaly :unavailable "fixture outcome publication interrupted" {})
              failed (with-redefs [durability/publish-bytes!
                                   (fn [tmp bytes place!]
                                     (cond
                                       @lost? outage
                                       (str/includes? (String. ^bytes bytes "UTF-8") ":placement/outcome")
                                       (do (publish! tmp bytes place!) (reset! lost? true) outage)
                                       :else (publish! tmp bytes place!)))]
                       ((:record-placement-outcome! authority) id outcome))
              peer (authority-for options)
              runtime (assoc options :authority peer :recover-plan! (fn [& _] (throw (ex-info "Unexpected plan lookup" {}))))]
          (is @lost?)
          (is (not (true? failed)))
          (is (contains? (:placement/unresolved ((:supervised-placement! peer) run-id 1)) :outcome))
          (reset! now (.plusSeconds ^Instant (get-in plan [:request :environment/expires-at]) 1))
          (is (= outcome (supervisor/recover! runtime (fn [& _] (throw (ex-info "Unexpected session restart" {})))
                                              (partial hosted/recover-placement! (:environment options) peer)
                                              (fn [] (throw (ex-info "Workflow unavailable" {}))) run-id {} {} 1)))
          (is (= {:placement/state :settled :placement/outcome outcome}
                 (select-keys ((:supervised-placement! peer) run-id 1) [:placement/state :placement/outcome])))
          (is (empty? ((:pending-placements peer)))))))))
