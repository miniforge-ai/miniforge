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
(ns ai.miniforge.agent-environment.staged-acquisition-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} example []
  (let [{:keys [a] :as w} (fx/world (env/fake-provider) :isolation/shared-kernel)]
    (assoc w :request (fx/request w a) :grant (fx/provision-grant w a))))

(deftest ^{:stratum 0} test-defer-failed-provision-cleanup-until-the-wait
  (let [provider (env/fake-provider {:fake/fail-step :step/workload})
        {:keys [a c] :as w} (fx/world provider :isolation/shared-kernel)
        request (fx/request w a)
        handle (env/start-initial-acquisition! c a (fx/provision-grant w a) request)]
    (is (= 1 (count @(:state provider))))
    (is (empty? (fx/outcomes w :environment/acquire)))
    (is (anomaly/anomaly? @handle))
    (is (empty? @(:state provider)))
    (is (identical? @handle @handle))
    (is (= 1 (count (fx/outcomes w :environment/acquire))))))

(defn- ^{:stratum 0} synchronous [provider]
  (reify protocol/EnvironmentProvider
    (capabilities [_] (protocol/capabilities provider))
    (probe [_ request] (protocol/probe provider request))
    (provision! [_ target request] (protocol/provision! provider target request))
    (observe [_ target] (protocol/observe provider target))
    (exec! [_ target command] (protocol/exec! provider target command))
    (write-file! [_ target path text] (protocol/write-file! provider target path text))
    (read-file [_ target path] (protocol/read-file provider target path))
    (cancel! [_ target] (protocol/cancel! provider target))
    (deprovision! [_ target] (protocol/deprovision! provider target))))

(defn- ^{:stratum 0} authorize! [{:keys [a run-id now expires-at grants]} keyed?]
  (let [scope {:environment/tenant-id (:acting/tenant-id a) :environment/run-id run-id}
        record (grant/issue {:principal (str (:acting/principal-id a)) :effect-class :effect/provision
                             :scope (cond-> scope keyed? (assoc :environment/namespace-key? true))
                             :expires-at expires-at}
                            now)]
    (swap! grants assoc (:grant/id record) record)
    record))

(deftest ^{:stratum 0} test-release-only-confirmed-unsent-submissions
  (doseq [reply [:ok :missing :failed :pending :created]]
    (let [fake (env/fake-provider)
          provider (reify
                     protocol/EnvironmentProvider
                     (capabilities [_] (protocol/capabilities fake))
                     (probe [_ request] (protocol/probe fake request))
                     (provision! [_ _ _] (throw (AssertionError. "unexpected provision")))
                     (observe [_ _] (throw (AssertionError. "unexpected observation")))
                     (exec! [_ _ _] (throw (AssertionError. "unexpected command")))
                     (write-file! [_ _ _ _] (throw (AssertionError. "unexpected write")))
                     (read-file [_ _ _] (throw (AssertionError. "unexpected read")))
                     (cancel! [_ _] (throw (AssertionError. "unexpected cancellation")))
                     (deprovision! [_ _] (throw (AssertionError. "unexpected cleanup")))
                     protocol/StagedProvision
                     (start-provision! [_ _ _]
                       (if (#{:pending :created} reply)
                         (delay {:provision/reconcile? true
                                 :provision/uid (when (= reply :created) "created-uid")
                                 :provision/steps [{:step/name (if (= reply :created) :step/pod-ready :step/namespace)
                                                    :step/outcome :outcome/uncertain}]})
                         (doto (delay protocol/not-submitted) force))))
          {:keys [c a] :as w} (fx/world provider :isolation/shared-kernel)
          settle! controller/settle-provision!
          down :anomalies.agent-environment/ledger-unavailable
          release! (fn [& args]
                     (case reply
                       :ok (apply settle! args)
                       :missing (do (apply settle! args) nil)
                       :failed (anomaly/sub-anomaly :unavailable down "Ledger unavailable" {})))
          refusal (with-redefs [controller/settle-provision! release!]
                    (force (env/start-initial-acquisition! c a (fx/provision-grant w a) (fx/request w a))))]
      (is (anomaly/anomaly? refusal))
      (when (#{:pending :created} reply)
        (is (= [:outcome/uncertain] (fx/outcomes w :environment/acquire)))
        (is (= [:state/provisioning] (mapv (comp :entry/state :ledger/entry) (store/entries (:controller/ledger c))))))
      (when (= reply :failed)
        (is (= down (anomaly/subtype refusal)))
        (is (= down (:receipt/reason (last @(:receipts w))))))
      (is (= (= reply :ok) (true? (get-in refusal [:anomaly/data :environment/not-submitted?]))))
      (is (nil? (get-in refusal [:anomaly/data :environment/pre-reservation?])))
      (is (= 1 (count (fx/outcomes w :environment/acquire)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-stage-only-the-first-acquisition
  (let [{:keys [a c grant request] :as w} (example)
        start! #(env/start-initial-acquisition! c a grant request)
        pending (start!)]
    (is (not (realized? pending)))
    (is (empty? (fx/outcomes w :environment/acquire)))
    (is (anomaly/anomaly? (start!)))
    (let [lease (:environment/lease @pending)]
      (is (= 1 (:lease/generation lease)))
      (is (identical? @pending @pending))
      (is (anomaly/anomaly? (start!)))
      (is (= :outcome/applied (:call/outcome (env/release! c a lease))))
      (is (anomaly/anomaly? (start!)))
      (is (= 2 (get-in (env/acquire! c a grant request) [:environment/lease :lease/generation]))))))

(deftest ^{:stratum 1} test-refuse-before-reserving
  (let [{:keys [a c grants grant request]} (example)]
    (swap! grants dissoc (:grant/id grant))
    (is (true? (get-in (env/start-initial-acquisition! c a grant request) [:anomaly/data :environment/pre-reservation?])))
    (is (empty? (store/entries (:controller/ledger c))))))

(deftest ^{:stratum 1} test-stage-refuses-otherwise-admissible-requests
  (doseq [scenario [:synchronous :dedicated :keyed :placement]]
    (let [caps (assoc world/default-capabilities :capabilities/namespace-key? true)
          provider (env/fake-provider {:fake/capabilities caps})
          runtime (if (= :synchronous scenario) (synchronous provider) provider)
          level (if (= :dedicated scenario) :isolation/dedicated-kernel :isolation/shared-kernel)
          {:keys [c a] :as w} (fx/world runtime level)
          request (fx/request w a)
          candidate (cond-> request
                      (= :keyed scenario) (assoc :environment/namespace-key? true)
                      (= :placement scenario) (assoc :environment/placement-id (:environment/template-hash request)))
          record (authorize! w (= :keyed scenario))
          denial (env/start-initial-acquisition! c a record candidate)]
      (is (= :anomalies.agent-environment/preflight-failed (anomaly/subtype denial)) (name scenario))
      (is (true? (get-in denial [:anomaly/data :environment/pre-reservation?])))
      (is (empty? (store/entries (:controller/ledger c))))
      (is (empty? @(:state provider)))
      (is (= 1 (get-in (env/acquire! c a record candidate) [:environment/lease :lease/generation]))))))

(comment (test-stage-only-the-first-acquisition))
