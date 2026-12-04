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
(ns ai.miniforge.agent-environment.lifecycle.sweep
  "Sweeps over a tenant's ledger entries. Orphan discovery: a key always
   names one namespace, so the provider is asked what it holds there, and
   an environment no generation of the entry owns is deleted by its UID.
   Stale entries: an expired claim or uncertain cleanup is settled without
   waiting for a replayed acquire."
  (:require
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.lifecycle.cleanup :as cleanup]
   [ai.miniforge.agent-environment.lifecycle.reconcile :as reconcile]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} tenant-entry?
  [acting entry]
  (= (:acting/tenant-id acting) (get-in entry [:entry/request :environment/tenant-id])))

(defn- ^{:stratum 0} stale?
  "True when a replayed acquire of `entry`'s own request would reconcile
   it at `now`: its claim expired, or its cleanup is uncertain."
  [now entry]
  (= :reconcile (:decision/kind (lease/acquire-decision entry (:entry/request entry) now))))

(defn- ^{:stratum 0} settled-stale!
  "Settle `entry` and report its key with the state the settle left, or
   the anomaly that stopped it."
  [c acting entry]
  (let [request (:entry/request entry)
        result (reconcile/settled! c acting request entry)
        k (lease/request-key request)]
    (if (anomaly/anomaly? result)
      {:stale/key k :stale/anomaly result}
      {:stale/key k :stale/state (get-in result [:ledger/after :entry/state])})))

(defn- ^{:stratum 0} deleted-orphan!
  "Delete `observed` at `target` by its UID, verify it gone, receipt the
   delete under `entry`'s run and task, and report it as the sweep's orphan."
  [c acting entry target observed]
  (let [uid (:observed/uid observed)
        generation (:observed/generation observed)
        {:keys [steps]} (cleanup/deleted c target uid)
        outcome (receipt/steps-outcome steps)
        subject (assoc (receipt/request-subject acting (:entry/request entry)) :receipt/environment-uid uid :receipt/lease-generation generation)]
    (controller/record! c subject :environment/sweep outcome steps nil)
    {:sweep/orphan {:orphan/namespace (:target/namespace target)
                    :orphan/uid uid
                    :orphan/generation generation
                    :orphan/outcome outcome}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} swept!
  "What sweeping `entry`'s namespace found: an orphan it deleted, a
   namespace the provider could not be asked about, or nil."
  [c acting entry]
  (let [target (controller/target entry)
        observed (protocol/observe (support/provider c) target)]
    (cond
      (anomaly/anomaly? observed) {:sweep/unobserved (:target/namespace target)}
      (lease/orphan? entry observed) (deleted-orphan! c acting entry target observed)
      :else nil)))

(defn ^{:stratum 1} reconcile-stale!
  [c acting]
  (anomaly/let-ok [entries (ledger/all-entries (:controller/ledger c))]
    (let [now (support/now c)
          stale (filter (every-pred (partial tenant-entry? acting) (partial stale? now)) entries)]
      {:sweep/settled (mapv (partial settled-stale! c acting) stale)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sweep-orphans!
  [c acting]
  (anomaly/let-ok [entries (ledger/all-entries (:controller/ledger c))]
    (let [found (into [] (comp (filter (partial tenant-entry? acting)) (keep (partial swept! c acting))) entries)]
      {:sweep/orphans (into [] (keep :sweep/orphan) found)
       :sweep/unobserved (into [] (keep :sweep/unobserved) found)})))
