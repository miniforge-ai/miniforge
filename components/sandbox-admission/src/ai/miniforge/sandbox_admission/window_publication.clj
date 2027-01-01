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
(ns ai.miniforge.sandbox-admission.window-publication
  "Publish the controller queue outside the fence. Confirm the exact signed row before acknowledgement."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.lease-window :as window]
   [malli.core :as m])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid? (m/validator env/Receipt))

(defn- ^{:stratum 0} available? [^ReentrantLock fence]
  (and (not (.isInterrupted (Thread/currentThread))) (not (.isHeldByCurrentThread fence))))

(defn- ^{:stratum 0} authentic? [custody payload signature]
  (and (intent/plain? signature) (= #{:signature/key-id :signature/value} (set (keys signature)))
       (signing/signed? custody payload signature)))

(defn- ^{:stratum 0} failure [error]
  (let [fatal (cleanup/fatal-cause error)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
  :pending)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} matches-lease? [receipt principal lease]
  (and (intent/plain? receipt) (valid? receipt)
       (#{:environment/readiness :environment/cancel} (:receipt/operation receipt))
       (= principal (:receipt/principal-id receipt))
       (= (:lease/tenant-id lease) (:receipt/tenant-id receipt))
       (= (:lease/task-id lease) (:receipt/task-id receipt))
       (= (:lease/run-id lease) (:receipt/run-id receipt))
       (= (:lease/environment-uid lease) (:receipt/environment-uid receipt))
       (= (:lease/generation lease) (:receipt/lease-generation receipt))))

(defn- ^{:stratum 1} install! [db key {:keys [custody expected fence]} receipt]
  (let [payload [expected key 1 receipt]
        signature (signing/sign custody payload)
        entry {:receipt receipt :signature signature}]
    (when (and (authentic? custody payload signature) (available? fence)
               (= {:ledger/revision 1} (store/write-entry! db key nil entry)))
      {:ledger/revision 1 :ledger/entry entry})))

(defn- ^{:stratum 1} confirmed? [db key {:keys [custody expected fence]} receipt row]
  (let [{:keys [signature] :as entry} (:ledger/entry row)]
    (and (intent/plain? row) (intent/plain? entry)
         (= {:ledger/revision 1 :ledger/entry {:receipt receipt :signature signature}} row)
         (authentic? custody [expected key 1 receipt] signature)
         (available? fence) (= row (store/confirm-entry! db key row)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish! [{:keys [custody expected ledger fence] :as ports} receipts principal lease]
  (try
    (let [queue (.get ^java.util.concurrent.atomic.AtomicReference receipts)
          receipt (peek queue)
          ready? (and (instance? ReentrantLock fence) (available? fence)
                      (intent/plain? expected) (= :file (:ledger/kind expected))
                      (satisfies? protocol/KeyCustody custody) (matches-lease? receipt principal lease))
          db (when ready? (ledger/pin-store ledger expected))
          key [:sandbox/window-receipt-v1 (:lease/tenant-id lease) (:receipt/id receipt)]
          prior (when (and db (ledger/durable? db) (satisfies? store/ConfirmEntry db))
                  (store/read-entry db key))
          row (if (= store/absent prior) (install! db key ports receipt) prior)]
      (cond
        (empty? queue) :idle
        (and (confirmed? db key ports receipt row) (available? fence)
             (window/acknowledge! receipts receipt)) :published
        :else :pending))
    (catch Exception e (failure e))))

(comment (matches-lease? {} nil {}))
