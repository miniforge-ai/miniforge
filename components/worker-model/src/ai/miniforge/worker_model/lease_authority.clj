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
(ns ai.miniforge.worker-model.lease-authority
  "Bind the hosted authority to the durable lease ledger it admits against."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} anchor-key [:worker-model/lease-store])

(defn- ^{:stratum 0} unavailable []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pin [root-ledger]
  (anomaly/let-ok [stored (store/read-entry root-ledger anchor-key)]
    (or (:ledger/entry stored) (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))))

(defn- ^{:stratum 1} anchored! [root-ledger environment]
  (let [stored (store/read-entry root-ledger anchor-key)
        existing (:ledger/entry stored)
        create? (and (nil? existing) (not (anomaly/anomaly? stored)))]
    (anomaly/let-ok [physical (or (env/lease-store-identity! environment create?) (unavailable))]
      (cond
        (anomaly/anomaly? stored)
        (anomaly/let-ok [recovered (or (control/resume-unconfirmed-create! root-ledger anchor-key physical) stored)]
          (if (:ledger/revision recovered) physical (unavailable)))
        existing (if (= existing physical) physical (unavailable))
        :else (anomaly/let-ok [_ (store/write-entry! root-ledger anchor-key nil physical)] physical)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} environment-for [{:keys [environment authority-ledger]} credential]
  (if (:credential/placement-id credential)
    (anomaly/let-ok [expected (pin authority-ledger)]
      (env/pin-lease-controller environment expected))
    environment))

(defn ^{:stratum 2} ready! [owner root-ledger environment]
  (grant/with-model-admission! owner [(effect/attempt-id anchor-key 0)]
    (fn [_]
      (anomaly/let-ok [expected (anchored! root-ledger environment)
                       written (env/probe-lease-store! environment)]
        (and (true? written)
             (= expected (env/lease-store-identity! environment false))
             (= expected (:ledger/entry (store/read-entry root-ledger anchor-key))))))))
