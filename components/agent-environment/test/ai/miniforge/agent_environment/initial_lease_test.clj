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
(ns ai.miniforge.agent-environment.initial-lease-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.agent-environment.lifecycle.active-lease :as active]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reopened [db confirm!]
  (reify
    store/DurableLedger
    (durable? [_] true)
    store/LedgerStore
    (read-entry [_ k] (store/read-entry db k))
    (write-entry! [_ _ _ _] (is false "Recovery cannot allocate or replace a lease"))
    (entries [_] (store/entries db))
    store/ConfirmEntry
    (confirm-entry! [_ k expected] (confirm! k expected))))

(defn- ^{:stratum 0} example []
  (let [{:keys [a] :as w} (fx/world (env/fake-provider) :isolation/shared-kernel)]
    (assoc w :request (fx/request w a) :grant (fx/provision-grant w a))))

(deftest ^{:stratum 0} test-only-the-original-workload-receives-input
  (let [dispatched (atom [])
        send! (fn [cmd]
                (swap! dispatched conj (:exec/stdin cmd))
                {:exec/exit 0 :exec/stdout "ok" :exec/stderr ""})
        provider (env/fake-provider {:fake/workload-uid "original" :fake/exec-fn send!})
        {:keys [a b c now grants] :as world} (fx/world provider :isolation/shared-kernel)
        grant (fx/provision-grant world a)
        request (fx/request world a)
        lease (:environment/lease (env/acquire! c a grant request))
        until (.plusSeconds now 60)
        command {:exec/argv ["cat"] :exec/stdin "sample" :exec/timeout-ms 5000}
        invoke! #(env/exec-on-workload! c %1 lease command %2 %3)]
    (is (map? lease))
    (is (anomaly/anomaly? (invoke! a "replacement" until)))
    (is (anomaly/anomaly? (invoke! a "original" now)))
    (is (anomaly/anomaly? (invoke! b "original" until)))
    (is (anomaly/anomaly? (invoke! a nil until)))
    (is (empty? @dispatched))
    (is (= "ok" (:exec/stdout (invoke! a "original" until))))
    (swap! grants dissoc (:grant/id grant))
    (is (anomaly/anomaly? (invoke! a "original" until)))
    (is (= ["sample"] @dispatched))))

(deftest ^{:stratum 0} test-fake-input-obeys-both-deadlines
  (let [now (java.time.Instant/parse "2026-01-01T00:00:00Z")
        seen (atom [])
        stopped (promise)
        driver (fn [cmd]
                 (swap! seen conj (:exec/stdin cmd))
                 (try (Thread/sleep 1000) (finally (deliver stopped true)))
                 {:exec/exit 0 :exec/stdout "late" :exec/stderr ""})
        provider (env/fake-provider {:fake/workload-uid "pod" :fake/exec-fn driver :fake/clock (constantly now)})
        target {:target/namespace "test" :target/uid "lease" :target/workload-uid "pod"}
        run! (fn [until ms]
               (protocol/exec-on-workload! provider target {:exec/stdin "sample" :exec/timeout-ms ms :exec/argv ["cat"]} until))]
    (reset! (:state provider) {"test" {:uid "lease"}})
    (is (anomaly/anomaly? (run! now 5000)))
    (is (empty? @seen))
    (is (anomaly/anomaly? (run! (.plusSeconds now 5) 150)))
    (is (true? (deref stopped 500 false)))
    (is (anomaly/anomaly? (run! (.plusMillis now 150) 5000)))
    (is (= ["sample" "sample"] @seen))))

(deftest ^{:stratum 0} test-retain-unconfirmed-execution
  (doseq [interrupt? [false true]]
    (let [release (promise)
          resisted (promise)
          ended (promise)
          caller (Thread/currentThread)
          run! (fn [_]
                 (try
                   (when interrupt? (.interrupt caller))
                   (deref release 5000 nil)
                   (catch InterruptedException _
                     (deliver resisted true)
                     (deref release 5000 nil))
                   (finally (deliver ended true))))
          provider (env/fake-provider {:fake/workload-uid "pod" :fake/exec-fn run!})
          {:keys [a c now] :as w} (fx/world provider :isolation/shared-kernel)
          held (:environment/lease (fx/acquire w a (fx/request w a)))
          cmd {:exec/argv ["cat"] :exec/stdin "sample" :exec/timeout-ms (if interrupt? 5000 500)}]
      (try
        (let [result (env/exec-on-workload! c a held cmd "pod" (.plusSeconds now 20))
              flagged? (Thread/interrupted)
              entry (controller/entry c (lease/lease-key held))]
          (is (= interrupt? flagged?))
          (is (true? (deref resisted 2000 false)))
          (is (not (realized? ended)))
          (is (true? (get-in result [:anomaly/data :call/may-still-run?])))
          (is (= [true] (mapv :admission/end-unseen? (vals (:entry/admissions entry))))))
        (finally
          (deliver release true)
          (is (true? (deref ended 2000 false))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-recover-only-the-original-live-request
  (let [{:keys [a b c grant request] :as w} (example)
        id (:grant/id grant)
        lookup #(env/initial-acquisition c a id %)]
    (is (nil? (lookup request)))
    (is (empty? (fx/outcomes w :environment/acquire)))
    (let [lease (:environment/lease (env/acquire! c a grant request))]
      (is (= 1 (:lease/generation lease)))
      (is (nil? (env/placement-lease c a request)))
      (is (nil? (env/initial-acquisition c b id request)))
      (is (nil? (env/initial-acquisition c (assoc a :acting/principal-id (random-uuid)) id request)))
      (is (nil? (env/initial-acquisition c a (random-uuid) request)))
      (is (anomaly/anomaly? (env/initial-acquisition c a nil request)))
      (is (anomaly/anomaly? (lookup (dissoc request :environment/task-id))))
      (doseq [wrong [(assoc request :environment/policy-hash (:environment/template-hash request))
                     (assoc request :environment/task-id (random-uuid))
                     (assoc request :environment/run-id (random-uuid))
                     (update-in request [:environment/limits :limits/memory-mib] inc)]]
        (is (nil? (lookup wrong))))
      (is (= lease (:environment/lease (lookup request))))
      (is (= [:outcome/applied] (fx/outcomes w :environment/acquire)))
      (is (= :outcome/applied (:call/outcome (env/release! c a lease))))
      (is (nil? (lookup request)))
      (is (= 2 (get-in (env/acquire! c a grant request) [:environment/lease :lease/generation])))
      (is (nil? (lookup request))))))

(deftest ^{:stratum 1} test-recheck-the-grant-and-exclude-worker-placements
  (let [{:keys [a c grant grants request]} (example)
        id (:grant/id grant)]
    (is (some? (:environment/lease (env/acquire! c a grant request))))
    (swap! grants dissoc id)
    (is (nil? (env/initial-acquisition c a id request))))
  (let [{:keys [a c grant request]} (example)
        tagged (assoc request :environment/placement-id (:environment/template-hash request))
        lease (:environment/lease (env/acquire! c a grant tagged))]
    (is (some? lease))
    (is (= lease (env/placement-lease c a tagged)))
    (is (nil? (env/initial-acquisition c a (:grant/id grant) tagged)))))

(deftest ^{:stratum 1} test-observe-replacement-and-concurrent-release
  (let [{:keys [a c grant request]} (example)
        acquired (env/acquire! c a grant request)]
    (is (some? (:environment/lease acquired)))
    (fake/replace-uid! (:controller/provider c) (:environment/namespace acquired))
    (is (nil? (:environment/lease (env/initial-acquisition c a (:grant/id grant) request)))))
  (let [{:keys [a c grant request]} (example)
        lease (:environment/lease (env/acquire! c a grant request))
        confirm active/active-lease
        released (atom nil)]
    (with-redefs [active/active-lease
                  (fn [controller actor token]
                    (let [live (confirm controller actor token)]
                      (is (= lease (:environment/lease live)))
                      (reset! released (:call/outcome (env/release! c a lease)))
                      live))]
      (is (nil? (env/initial-acquisition c a (:grant/id grant) request))))
    (is (= :outcome/applied @released))))

(deftest ^{:stratum 1} test-require-the-exact-durable-row-after-reopening
  (let [{:keys [a c grant request] :as w} (example)
        lease (:environment/lease (env/acquire! c a grant request))
        db (:controller/ledger c)
        key (mapv request [:environment/tenant-id :environment/run-id :environment/task-id])
        row (store/read-entry db key)
        seen (atom [])
        lookup (fn [reply]
                 (let [confirm! (fn [k expected] (swap! seen conj [k expected]) reply)
                       controller (assoc c :controller/ledger (reopened db confirm!))]
                   (env/initial-acquisition controller a (:grant/id grant) request)))]
    (is (pos-int? (:ledger/revision row)))
    (with-redefs [ledger/durable? (constantly true)]
      (is (nil? (env/initial-acquisition c a (:grant/id grant) request))))
    (is (= faults/down (lookup faults/down)))
    (is (nil? (lookup (update row :ledger/revision inc))))
    (is (nil? (lookup (assoc-in row [:ledger/entry :entry/grant-id] (random-uuid)))))
    (is (= lease (:environment/lease (lookup row))))
    (is (= (repeat 4 [key row]) @seen))
    (is (= [:outcome/applied] (fx/outcomes w :environment/acquire)))))

(deftest ^{:stratum 1} test-observe-without-restoring-authority
  (let [{:keys [a b c grant grants request] :as w} (example)
        id (:grant/id grant)
        observe #(env/observe-initial-acquisition c a id request)
        {:environment/keys [lease namespace]} (env/acquire! c a grant request)
        state (:state (:controller/provider c))]
    (is (some? lease))
    (is (nil? (env/observe-initial-acquisition c b id request)))
    (is (nil? (env/observe-initial-acquisition c a (random-uuid) request)))
    (is (nil? (env/observe-initial-acquisition c a id (update-in request [:environment/limits :limits/memory-mib] inc))))
    (let [expired (assoc c :controller/clock (constantly (:environment/expires-at request)))]
      (is (nil? (:environment/lease (env/initial-acquisition expired a id request))))
      (is (= lease (:environment/lease (env/observe-initial-acquisition expired a id request)))))
    (swap! state assoc-in [namespace :ready?] false)
    (is (nil? (:environment/lease (env/initial-acquisition c a id request))))
    (is (= lease (:environment/lease (observe))))
    (swap! grants dissoc id)
    (swap! state assoc-in [namespace :ready?] true)
    (is (= lease (:environment/lease (observe))))
    (is (nil? (env/initial-acquisition c a id request)))
    (swap! state assoc-in [namespace :generation] 2)
    (is (nil? (observe)))
    (swap! state update namespace assoc :generation 1 :uid (str (random-uuid)))
    (is (nil? (observe)))
    (is (= [:outcome/applied] (fx/outcomes w :environment/acquire)))))

(deftest ^{:stratum 1} test-reread-original-record-after-provider-observation
  (let [{:keys [a c grant request]} (example)
        lease (:environment/lease (env/acquire! c a grant request))
        db (:controller/ledger c)
        read! (fn [confirm!]
                (let [controller (assoc c :controller/ledger (reopened db confirm!))]
                  (env/observe-initial-acquisition controller a (:grant/id grant) request)))]
    (is (some? lease))
    (is (= lease (:environment/lease (read! (fn [_ row] row)))))
    (is (nil? (read! (fn [_ row] (update row :ledger/revision inc)))))
    (is (nil? (read! (fn [_ row] (assoc-in row [:ledger/entry :entry/state] :state/released)))))
    (is (= faults/down (read! (constantly faults/down))))))
