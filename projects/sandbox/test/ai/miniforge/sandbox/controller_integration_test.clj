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
(ns ai.miniforge.sandbox.controller-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.acquisition :as acquisition]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.controller-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files)
           (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} swap-store! [calls leases directory original _]
  (when (= 3 (swap! calls inc))
    (Files/move (.toPath (java.io.File. leases)) (.toPath (java.io.File. directory "original"))
                (make-array java.nio.file.CopyOption 0))
    (is (not= original (store/store-identity! (ledger/file-ledger leases) true))))
  fx/context)

(defn- ^{:stratum 0} lost-reply! [inspect! fence handle]
  (is (not (.isHeldByCurrentThread fence)))
  (is (some? (:lease (inspect! handle))))
  nil)

(defn- ^{:stratum 0} withdraw! [ports id]
  (let [dir (:directory ports)
        tx (effect/read-record (str dir "/effects") id)]
    (is (not (anomaly/anomaly? (grant/revoke-stored! dir (:effect/grant-id tx) :revocation/operator w/epoch))))))

(defn- ^{:stratum 0} refuse! [result {:keys [ports target] :as config} id events]
  (let [leases (str (:directory ports) "/leases")
        runtime (checks/controller target leases (atom []))
        settings (acquisition/attach (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)) runtime)
        preflight? (= :refused result)
        data {:environment/pre-reservation? (not= :uncertain result)}
        deny! (fn [& _]
                (case result
                  :malformed {:anomaly/data data}
                  :missing nil
                  (anomaly/anomaly :unavailable "controller" data)))]
    (with-redefs [environment/start-initial-acquisition! deny!]
      (is (= (if preflight? :failed :unconfirmed) (worker/acquire! settings id))))
    (is (= (if preflight? 4 3) (count (events))))
    (is (empty? (store/entries (ledger/file-ledger leases))))))

(defn- ^{:stratum 0} check-fence! [start! fence & args]
  (is (.isHeldByCurrentThread fence))
  (let [pending (apply start! args)]
    (is (delay? pending))
    (is (not (realized? pending)))
    (delay
      (is (not (.isLocked fence)))
      @pending)))

(defn- ^{:stratum 0} mismatched-lease! [{:keys [ports target] :as config} id _]
  (let [runtime (checks/controller target (str (:directory ports) "/leases") (atom []))
        base (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target))
        start! environment/start-initial-acquisition!
        launches (atom 0)
        original (atom nil)
        alter-reply! (fn [& args]
                       (swap! launches inc)
                       (let [pending (apply start! args)]
                         (delay
                           (let [result @pending]
                             (reset! original (:environment/lease result))
                             (assoc-in result [:environment/lease :lease/task-id] (random-uuid))))))
        locator {:tenant fx/tenant :target target :operation-id id}]
    (with-redefs [environment/start-initial-acquisition! alter-reply!]
      (is (= :unconfirmed (worker/acquire! (acquisition/attach base runtime) id)))
      (is (= "provisioning" (:state ((:snapshot! config) id))))
      (is (= 1 (:lease/generation @original)))
      (let [reopened (acquisition/attach base runtime)
            read-only (dissoc reopened :start! :observe!)]
        (is (= :acquired (worker/recover! read-only id)))
        (is (= @original (get-in (admission/recover-acquisition! ports locator (constantly nil))
                                 [:observation :lease])))
        (is (= :blocked (worker/acquire! reopened id))))
      (is (= 1 @launches)))))

(defn- ^{:stratum 0} installed [inner binding observed!]
  (reify
    provider/RecoveryBinding
    (recovery-binding [_] binding)
    provider/StagedProvision
    (start-provision! [_ target request] (provider/start-provision! inner target request))
    provider/EnvironmentProvider
    (capabilities [_] (provider/capabilities inner))
    (probe [_ request] (provider/probe inner request))
    (observe [_ target] (observed!) (provider/observe inner target))
    (provision! [_ _ _] (throw (AssertionError. "unexpected provision")))
    (deprovision! [_ _] (throw (AssertionError. "unexpected delete")))
    (cancel! [_ _] (throw (AssertionError. "unexpected cancel")))
    (exec! [_ _ _] (throw (AssertionError. "unexpected exec")))
    (read-file [_ _ _] (throw (AssertionError. "unexpected read")))
    (write-file! [_ _ _ _] (throw (AssertionError. "unexpected write")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-restart-after-the-lease-was-recorded
  (w/exercise!
   (fn [{:keys [ports target fence] :as config} id events]
     (let [settings (checks/controller target (str (:directory ports) "/leases") (atom []))
           pin (apply str (repeat 64 "a"))
           observed (atom 0)
           allowed (atom true)
           calls (atom [])
           access? (fn [actor scope] (swap! calls conj [actor scope]) @allowed)
           mount (partial installed (:provider settings))
           service (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target))
           attach (partial acquisition/attach service)
           runtime (assoc settings :provider (mount pin #(swap! observed inc)))
           launched (attach runtime)
           lost (fn [handle]
                  (is (nil? ((:observe! (attach runtime)) handle)))
                  (lost-reply! (:observe! launched) fence handle))
           approved (assoc runtime :authorize-recovery? access?)
           probe! #(worker/recover! (dissoc (attach %) :start! :observe!) id)]
       (is (= :unconfirmed (worker/acquire! (assoc launched :observe! lost) id)))
       (is (= 3 (count (events))))
       (withdraw! ports id)
       (reset! observed 0)
       (doseq [other [settings runtime (assoc runtime :authorize-recovery? (constantly :allow))
                      (assoc approved :provider (mount (apply str (repeat 64 "b")) #(swap! observed inc)))]]
         (is (= :unconfirmed (probe! other)))
         (is (= 3 (count (events)))))
       (is (zero? @observed))
       (is (empty? @calls))
       (is (= :unconfirmed (probe! (assoc approved :provider (mount pin #(reset! allowed false))))))
       (is (= 3 (count (events))))
       (reset! allowed true)
       (is (= :acquired (probe! approved)))
       (is (= 4 (count (events))))
       (is (= 1 @observed))
       (is (= 4 (count @calls)))
       (is (= 1 (count (distinct @calls))))
       (let [[actor scope] (first @calls)]
         (is (= (:acting settings) actor))
         (is (= pin (:binding scope)))
         (is (= 1 (:generation scope)))
         (is (uuid? (:grant-id scope)))
         (is (= fx/actor (get-in scope [:request :environment/principal-id]))))))))

(deftest ^{:stratum 1} test-recover-original-lease-after-a-mismatched-reply
  (w/exercise! mismatched-lease!))

(defn- ^{:stratum 1} reopen! [lost? {:keys [ports target] :as config} id _]
  (let [receipts (atom [])
        leases (str (:directory ports) "/leases")
        runtime (checks/controller target leases receipts)
        ;; A worker must finish even when its commit holds the only store permit.
        base (assoc config :ports (assoc ports :gate (Semaphore. 1))
                    :current! (constantly fx/context) :resolve! (partial w/plan target))
        attach #(acquisition/attach base %)
        attached (attach runtime)
        active (if lost? (assoc attached :observe! (partial lost-reply! (:observe! attached) (:fence config))) attached)
        locator {:tenant fx/tenant :target target :operation-id id}]
    (is (nil? (acquisition/attach (dissoc base :fence) runtime)))
    (checks/reject-unlocked! attached runtime)
    (checks/reject-invalid! attach runtime ports)
    (is (empty? @receipts))
    (is (fn? (:probe! attached)))
    (with-redefs [environment/start-initial-acquisition!
                  (partial check-fence! environment/start-initial-acquisition! (:fence config))]
      (is (= (if lost? :unconfirmed :acquired) (worker/acquire! active id))))
    (is (seq @receipts))
    (when lost? (withdraw! ports id))
    (checks/recover! attach runtime config attached id)
    (let [settled (admission/recover-acquisition! ports locator (constantly nil))]
      (is (= :acquired (:outcome settled)))
      (is (= 1 (get-in settled [:observation :lease :lease/generation])))
      (is (= :blocked (worker/acquire! (attach runtime) id))))))

(defn- ^{:stratum 1} replace-store! [{:keys [ports target] :as config} id _]
  (let [calls (atom 0)
        receipts (atom [])
        directory (:directory ports)
        leases (str directory "/leases")
        runtime (checks/controller target leases receipts)
        current! (partial swap-store! calls leases directory (:expected runtime))
        settings (acquisition/attach (assoc config :current! current! :resolve! (partial w/plan target)) runtime)]
    (is (= :failed (worker/acquire! settings id)))
    (is (= 3 @calls))
    (is (empty? @receipts))
    (is (empty? (store/entries (ledger/file-ledger leases))))))

(deftest ^{:stratum 1} test-require-positive-evidence-of-non-submission
  (doseq [result [:malformed :missing :uncertain :refused]] (w/exercise! (partial refuse! result))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-acquire-and-reopen-the-first-controller-lease
  (doseq [lost? [false true]]
    (w/exercise! (partial reopen! lost?))))

(deftest ^{:stratum 2} test-replaced-lease-store-stops-the-handoff
  (w/exercise! replace-store!))

(comment (test-acquire-and-reopen-the-first-controller-lease))
