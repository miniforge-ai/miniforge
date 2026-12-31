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
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.acquisition :as acquisition]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.controller-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} lost-reply! [inspect! fence handle]
  (is (not (.isHeldByCurrentThread fence)))
  (is (some? (:lease (inspect! handle))))
  nil)

(defn- ^{:stratum 0} withdraw! [ports id]
  (let [dir (:directory ports)
        tx (effect/read-record (str dir "/effects") id)]
    (is (not (anomaly/anomaly? (grant/revoke-stored! dir (:effect/grant-id tx) :revocation/operator w/epoch))))))

(defn- ^{:stratum 0} check-fence! [start! fence & args]
  (is (.isHeldByCurrentThread fence))
  (let [pending (apply start! args)]
    (is (delay? pending))
    (is (not (realized? pending)))
    (delay
      (is (not (.isLocked fence)))
      @pending)))

;------------------------------------------------------------------------------ Layer 1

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-acquire-and-reopen-the-first-controller-lease
  (doseq [lost? [false true]]
    (w/exercise! (partial reopen! lost?))))

(comment (test-acquire-and-reopen-the-first-controller-lease))
