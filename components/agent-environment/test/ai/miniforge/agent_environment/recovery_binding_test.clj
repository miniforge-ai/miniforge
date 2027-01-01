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
(ns ai.miniforge.agent-environment.recovery-binding-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle.provisioning :as provisioning]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as stores]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} pin (apply str (repeat 64 "a")))

(defn- ^{:stratum 0} provider [binding observe! & [delete!]]
  (reify
    protocol/RecoveryBinding
    (recovery-binding [_] binding)
    protocol/StagedProvision
    (start-provision! [_ _ _]
      (delay {:provision/uid "cluster/namespace" :provision/workload-uid "pod"
              :provision/reconcile? true
              :provision/steps [{:step/name :step/pod-ready :step/outcome :outcome/uncertain}]}))
    protocol/EnvironmentProvider
    (capabilities [_] {})
    (probe [_ _] [])
    (observe [_ target] (observe! target))
    (provision! [_ _ _] (throw (AssertionError. "unexpected provision")))
    (deprovision! [_ target] (if delete! (delete! target) (throw (AssertionError. "unexpected delete"))))
    (cancel! [_ _] (throw (AssertionError. "unexpected cancel")))
    (exec! [_ _ _] (throw (AssertionError. "unexpected command")))
    (read-file [_ _ _] (throw (AssertionError. "unexpected read")))
    (write-file! [_ _ _ _] (throw (AssertionError. "unexpected write")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} never-settle-an-unverified-reservation
  (let [{:keys [a c inner] :as world} (faults/outage-world)
        req (fx/request world a)
        key (lease/request-key req)
        entry #(ledger/entry inner key)
        id (faults/grant-id world)
        calls (atom [])
        absent! (fn [target] (swap! calls conj target) {:observed/uid nil})
        launch (assoc c :controller/provider (provider pin absent!))
        restart (fn [p authorize?]
                  (faults/controller-over world inner {:provider p :clock faults/later :authorize-recovery? authorize?}))
        granted? (fn [actor scope]
                   (and (= a actor) (= scope {:binding pin :request req :generation 1 :grant-id id})))
        right (provider pin absent!)
        wrong (provider (apply str (repeat 64 "b")) absent!)]
    (is (= :new (:decision/kind (controller/claim! launch req id true))))
    (is (= pin (:entry/recovery-binding (entry))))
    (is (nil? (:entry/environment (entry))))
    (doseq [other [(faults/late-controller world) (restart wrong granted?)
                   (restart right (constantly :allow)) (restart right (constantly false))]]
      (is (anomaly/anomaly? (get-in (env/reconcile-stale! other a) [:sweep/settled 0 :stale/anomaly])))
      (is (= [(lease/namespace-name req)] (:sweep/unobserved (env/sweep-orphans! other a))))
      (is (= :state/provisioning (:entry/state (entry)))))
    (is (empty? @calls))
    (is (= :refuse (:decision/kind (controller/claim! (restart wrong granted?) req id))))
    (let [active? (atom true)
          raced (provider pin (fn [target] (reset! active? false) (absent! target)))
          other (restart raced (fn [actor scope] (and @active? (granted? actor scope))))]
      (is (anomaly/anomaly? (get-in (env/reconcile-stale! other a) [:sweep/settled 0 :stale/anomaly])))
      (is (= :state/provisioning (:entry/state (entry)))))
    (is (= :state/released (get-in (env/reconcile-stale! (restart right granted?) a) [:sweep/settled 0 :stale/state])))
    (is (= 2 (count @calls)))
    (is (= pin (:entry/recovery-binding (entry))))))

(deftest ^{:stratum 1} invalid-binding-never-reserves
  (let [{:keys [c a inner] :as world} (faults/outage-world)
        req (fx/request world a)]
    (doseq [bad [nil "" "invalid" false]]
      (let [service (assoc c :controller/provider (provider bad identity))]
        (is (= :refuse (:decision/kind (controller/claim! service req (faults/grant-id world)))))
        (is (nil? (ledger/entry inner (lease/request-key req))))))))

(deftest ^{:stratum 1} reopen-after-claim-loss
  (let [dir (java.nio.file.Files/createTempDirectory "bound-" (make-array java.nio.file.attribute.FileAttribute 0))
        world (faults/outage-world)
        a (:a world)
        req (fx/request world a)
        id (faults/grant-id world)
        key (lease/request-key req)
        current (provider pin (constantly {:observed/uid nil}))
        open! #(stores/file-ledger (str dir))
        start (faults/controller-over world (open!) {:provider current})
        restart #(faults/controller-over world (open!) {:provider % :clock faults/later
                                                        :authorize-recovery? (constantly true)})]
    (is (= :new (:decision/kind (controller/claim! start req id true))))
    (is (= pin (:entry/recovery-binding (ledger/entry (open!) key))))
    (is (anomaly/anomaly? (get-in (env/reconcile-stale! (restart (env/fake-provider)) a) [:sweep/settled 0 :stale/anomaly])))
    (is (= :state/provisioning (:entry/state (ledger/entry (open!) key))))
    (is (= :state/released (get-in (env/reconcile-stale! (restart current) a) [:sweep/settled 0 :stale/state])))
    (is (= :state/released (:entry/state (ledger/entry (open!) key))))))

(deftest ^{:stratum 1} retain-created-identity-until-authorized-adoption
  (doseq [placement [nil (apply str (repeat 64 "b"))]]
    (let [{:keys [a c inner] :as world} (faults/outage-world)
          req (cond-> (fx/request world a) placement (assoc :environment/placement-id placement))
          entry #(ledger/entry inner (lease/request-key req))
          id (faults/grant-id world)
          seen (atom "replacement")
          calls (atom [])
          service (provider pin (fn [target]
                                  (swap! calls conj target)
                                  {:observed/uid @seen :observed/generation 1 :observed/ready? true}))
          launch (assoc c :controller/provider service)
          restart (faults/controller-over world inner {:provider service :clock faults/later
                                                       :authorize-recovery? (constantly true)})]
      (is (= :new (:decision/kind (controller/claim! launch req id true))))
      (let [result @(provisioning/provision launch a req 1 true)]
        (is (anomaly/anomaly? result))
        (is (nil? (get-in result [:anomaly/data :environment/lease])))
        (is (empty? @calls))
        (is (nil? (:entry/environment (entry))))
        (is (= :state/provisioning (:entry/state (entry)))))
      (is (anomaly/anomaly? (get-in (env/reconcile-stale! restart a) [:sweep/settled 0 :stale/anomaly])))
      (is (= :state/provisioning (:entry/state (entry))))
      (reset! seen "cluster/namespace")
      (is (= :state/provisioned (get-in (env/reconcile-stale! restart a) [:sweep/settled 0 :stale/state])))
      (is (= 2 (count @calls)))
      (doseq [target @calls]
        (is (= ["cluster/namespace" "pod" placement] (mapv target [:target/uid :target/workload-uid :target/placement-id]))))
      (is (= "pod" (get-in (entry) [:entry/environment :environment/workload-uid])))
      (is (nil? (:entry/claim (entry)))))))

(deftest ^{:stratum 1} late-or-unrecorded-create-never-grants-a-lease
  (doseq [scenario [:unavailable :released]]
    (let [{:keys [a c faults inner] :as world} (faults/outage-world)
          req (fx/request world a)
          launch (assoc c :controller/provider (provider pin (fn [_] (throw (AssertionError. "unexpected read")))))]
      (is (= :new (:decision/kind (controller/claim! launch req (faults/grant-id world) true))))
      (let [pending (provisioning/provision launch a req 1 true)]
        (case scenario
          :released (faults/abandon! world req)
          :unavailable (swap! faults assoc :writes 0))
        (is (anomaly/anomaly? @pending))
        (let [receipt (last (faults/receipts-of world :environment/acquire))
              data (:anomaly/data @pending)]
          (is (= ["cluster/namespace" 1] (mapv receipt [:receipt/environment-uid :receipt/lease-generation])))
          (is (= [(:receipt/id receipt)] (:receipt/ids data)))
          (is (= ["cluster/namespace" "pod"] (mapv data [:environment/uid :environment/workload-uid])))
          (is (not (contains? data :environment/lease))))
        (let [entry (ledger/entry inner (lease/request-key req))]
          (is (= (if (= scenario :released) :state/released :state/provisioning) (:entry/state entry)))
          (is (nil? (get-in entry [:entry/claim :claim/created])))
          (is (nil? (lease/current-lease entry))))))))

(deftest ^{:stratum 1} retain-late-workload-evidence-without-reopening
  (doseq [state [:state/cancelled :state/releasing :state/released]]
    (let [{:keys [a c inner] :as world} (faults/outage-world)
          req (fx/request world a)
          launch (assoc c :controller/provider (provider pin identity))
          uid "cluster/namespace"
          env {:environment/request req :environment/uid uid :environment/namespace (lease/namespace-name req)
               :environment/lease (lease/lease-for req uid 1)}]
      (is (= :new (:decision/kind (controller/claim! launch req (faults/grant-id world) true))))
      (let [pending (provisioning/provision launch a req 1 true)
            settled (:ledger/after (controller/settle-provision! launch req 1 state env))]
        (is (anomaly/anomaly? @pending))
        (is (= (cond-> settled (not= state :state/released) (assoc-in [:entry/environment :environment/workload-uid] "pod"))
               (ledger/entry inner (lease/request-key req))))))))

(deftest ^{:stratum 1} retain-created-identity-across-cleanup-retries
  (doseq [[placement binding] [[nil :recovery/unbound] [nil pin] [(apply str (repeat 64 "b")) pin]]]
    (let [{:keys [a c inner] :as world} (faults/outage-world)
          req (cond-> (fx/request world a) placement (assoc :environment/placement-id placement))
          entry #(ledger/entry inner (lease/request-key req))
          calls (atom [])
          observe! (fn [target]
                     (swap! calls conj target)
                     {:observed/uid "cluster/namespace" :observed/generation 1 :observed/ready? false})
          delete! (fn [target] (swap! calls conj target) {:deprovision/steps []})
          service (provider binding observe! delete!)
          launch (assoc c :controller/provider service)
          restart #(faults/controller-over world inner {:provider service :clock % :authorize-recovery? (constantly true)})]
      (is (= :new (:decision/kind (controller/claim! launch req (faults/grant-id world) true))))
      (is (anomaly/anomaly? @(provisioning/provision launch a req 1 true)))
      (doseq [clock [faults/later faults/much-later]]
        (is (= :state/cleanup-uncertain (get-in (env/reconcile-stale! (restart clock) a) [:sweep/settled 0 :stale/state])))
        (is (= "pod" (get-in (entry) [:entry/environment :environment/workload-uid])))
        (is (= 3 (count @calls)))
        (is (every? #(= ["cluster/namespace" "pod" 1] (mapv % [:target/uid :target/workload-uid :target/generation])) @calls))
        (reset! calls [])))))

(comment (invalid-binding-never-reserves))
