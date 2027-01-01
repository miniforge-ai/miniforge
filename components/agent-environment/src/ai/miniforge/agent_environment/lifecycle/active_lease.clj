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
(ns ai.miniforge.agent-environment.lifecycle.active-lease
  "Confirm the provider identity and read the current active lease."
  (:require
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle :as lifecycle]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.recovery :as recovery]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} admitted-entry [c acting lease]
  (let [{:keys [entry refusal]} (support/entry-check c :environment/exec acting lease)]
    (cond
      (anomaly/anomaly? refusal) refusal
      refusal nil
      :else entry)))

(defn- ^{:stratum 0} checked [k result]
  (if (anomaly/anomaly? result) (ledger/store-failure result k) result))

(defn- ^{:stratum 0} confirm! [db k row]
  ;; A second read alone can still see an interrupted file publication.
  (cond
    (satisfies? store/ConfirmEntry db) (store/confirm-entry! db k row)
    (not (ledger/durable? db)) (store/read-entry db k)))

(defn- ^{:stratum 0} eligible? [acting request]
  (and (= :isolation/shared-kernel (:environment/isolation request))
       (not (contains? request :environment/placement-id))
       (not (contains? request :environment/namespace-key?))
       (= (:acting/tenant-id acting) (:environment/tenant-id request))
       (= (:acting/principal-id acting) (:environment/principal-id request))))

(defn- ^{:stratum 0} original-token [{:ledger/keys [entry revision]} grant-id request states]
  (let [token (lease/current-lease entry)]
    (when (and (pos-int? revision) (contains? states (:entry/state entry))
               (= 1 (:entry/generation entry) (:lease/generation token))
               (= grant-id (:entry/grant-id entry))
               (= request (:entry/request entry)) (lease/same-request? entry request)
               (= (lease/request-key request) (lease/lease-key token)))
      token)))

(defn- ^{:stratum 0} observed? [c acting row token request]
  (let [{:environment/keys [namespace uid] :as environment} (get-in row [:ledger/entry :entry/environment])]
    (when (and (string? uid) (seq uid) (= token (lease/lease-for request uid 1))
               (= request (:environment/request environment))
               (= namespace (lease/namespace-name request)))
      (anomaly/let-ok [seen (recovery/observe! c acting (:ledger/entry row)
                                               {:target/namespace namespace :target/uid uid :target/generation 1} false)]
        (and (= uid (:observed/uid seen)) (= 1 (:observed/generation seen)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirmed-binding! [db k row]
  (anomaly/let-ok [confirmed (checked k (confirm! db k row))]
    (when (= row confirmed)
      (select-keys (get-in row [:ledger/entry :entry/environment])
                   [:environment/lease :environment/workload-uid]))))

(defn ^{:stratum 1} active-lease
  [c acting lease]
  (anomaly/let-ok [status (lifecycle/readiness c acting lease (some? (:controller/model-authority c)))
                   entry (when (or (true? (:readiness/ready? status)) (:controller/model-authority c))
                           (admitted-entry c acting lease))]
    (when entry
      (anomaly/let-ok [denial (support/grant-record-refusal c (:entry/grant-id entry) acting (:entry/request entry))]
        (when (nil? denial)
          (anomaly/let-ok [live (admitted-entry c acting lease)]
            (when live
              (if (true? (:readiness/ready? status))
                {:environment/lease lease
                 :environment/expires-at (lease/->instant (get-in live [:entry/request :environment/expires-at]))}
                (refusal/reason-anomaly :anomalies.agent-environment/environment-not-ready {})))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe-initial-acquisition [c acting grant-id request]
  (when (eligible? acting request)
    (let [k (lease/request-key request)
          db (:controller/ledger c)]
      (anomaly/let-ok [row (checked k (store/read-entry db k))
                       token (original-token row grant-id request #{:state/provisioned :state/cancelled})
                       found? (when token (observed? c acting row token request))]
        (when found? (confirmed-binding! db k row))))))

(defn ^{:stratum 2} initial-acquisition [c acting grant-id request]
  (when (eligible? acting request)
    (let [k (lease/request-key request)
          db (:controller/ledger c)]
      (anomaly/let-ok [row (checked k (store/read-entry db k))
                       token (original-token row grant-id request #{:state/provisioned})
                       live (when token (active-lease c acting token))]
        (when (and token (= token (:environment/lease live)))
          (confirmed-binding! db k row))))))

(comment ::active-lease)
