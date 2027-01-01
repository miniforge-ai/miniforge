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
(ns ai.miniforge.sandbox-http.orders-approval
  "API surface class 1. Confirm one protected local orders dispatch decision."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [fence]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} pinned [{:keys [ledger expected custody]}]
  (when (and (response/plain? expected) (= :file (:ledger/kind expected))
             (satisfies? protocol/KeyCustody custody) (satisfies? store/ConfirmEntry ledger)
             (ledger/durable? ledger))
    (ledger/pin-store ledger expected)))

(defn- ^{:stratum 0} current! [{:keys [context ports policy-revision target tenant policy-hash expires-at]}
                               {:keys [operation-id request] :as basis}]
  (let [matches (and (uuid? operation-id) (uuid? target) (uuid? tenant)
                     (= tenant (get-in basis [:scope :environment/tenant-id]))
                     (= "orders" (:plan-ref request)) (instance? Instant expires-at)
                     (pos-int? policy-revision) (= policy-revision (get-in context [:snapshot :mapping-revision]))
                     (string? policy-hash) (re-matches #"[0-9a-f]{64}" policy-hash)
                     (= basis (admission/provision-input! ports context operation-id)))
        view (when matches (admission/create-view! ports context operation-id))
        admitted (some-> (:requested-at view) Instant/parse)]
    (when (and admitted (= operation-id (:operation-id view)))
      {:admission basis :principal (get-in context [:principal :principal/id]) :target target
       :policy :allow :admitted-at admitted :expires-at expires-at
       :policy-revision policy-revision :policy-hash policy-hash})))

(defn- ^{:stratum 0} retain! [db key custody statement]
  (let [signature (signing/sign custody statement)]
    (when (and (response/plain? signature) (signing/signed? custody statement signature)
               (= {:ledger/revision 1} (store/write-entry! db key nil signature)))
      {:ledger/revision 1 :ledger/entry signature})))

(defn- ^{:stratum 0} statement [{:keys [context ports approval-store cluster transport-hash] :as config} key approval]
  (cond-> [(:expected approval-store) key 1 (:expected ports) (:session context) (:caller context)
           (get-in context [:snapshot :controllers (:principal approval)]) approval]
    (or (contains? config :cluster) (contains? config :transport-hash)) (conj [:kubernetes/cluster-uid cluster transport-hash])))

(defn- ^{:stratum 0} original? [{:keys [context tenant] :as config} approval]
  (let [fields [:target :policy-revision :policy-hash :expires-at]]
    (and (response/plain? approval) (= :allow (:policy approval))
         (= tenant (get-in approval [:admission :scope :environment/tenant-id]))
         (= (:principal approval) (get-in context [:principal :principal/id]))
         (= (:policy-revision approval) (get-in context [:snapshot :mapping-revision]))
         (= (select-keys config fields) (select-keys approval fields)))))

(defn ^{:stratum 0} lookup!
  "Only for read-only approval checks before submission. Never wrap a provider effect."
  [read! & args]
  (try+
    (apply read! args)
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} permitted? [{:keys [ports fence authorized?]} {:keys [admitted-at expires-at] :as approval}]
  (let [now (when (and approval (held? fence) (true? (authorized? approval))) ((:clock ports)))]
    (and (instance? Instant now) (not (.isBefore ^Instant now admitted-at))
         (.isBefore ^Instant now expires-at) (held? fence))))

(defn- ^{:stratum 1} verified? [db key {:keys [custody]} statement record?]
  (let [prior (store/read-entry db key)
        row (if (and record? (= store/absent prior)) (retain! db key custody statement) prior)]
    (and (= 1 (:ledger/revision row)) (response/plain? (:ledger/entry row))
         (signing/signed? custody statement (:ledger/entry row))
         (= row (store/confirm-entry! db key row)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirm!
  "Use fresh trusted inputs under the authority fence. Supply the original
   absolute expiry, current policy digest and an independent positive check
   for this exact placement, live session, remaining budget and stop state.
   For an orders acquisition supply the independently verified kube-system
   UUID in :cluster and approved flattened content hash in :transport-hash.
   Pass true once for an explicitly approved decision. Use false to reopen.
   A match still requires revalidation of the plan and the worker grant."
  [config basis record?]
  (try+
    (let [{:keys [tenant fence context ports approval-store authorized?]} (when (response/plain? config) config)
          ready (and (held? fence) (boolean? record?) (fn? authorized?) (fn? (:clock ports))
                     (or (not-any? #(contains? config %) [:cluster :transport-hash])
                         (and (uuid? (:cluster config)) (string? (:transport-hash config))
                              (re-matches #"[a-f0-9]{64}" (:transport-hash config))))
                     (every? response/plain? [config context ports approval-store basis (:scope basis) (:request basis)]))
          db (when ready (pinned approval-store))
          approval (when (ledger/durable? db) (current! config basis))
          key [:sandbox/orders-approval-v1 tenant (:operation-id basis)]
          signed (statement config key approval)]
      (when (and (permitted? config approval) (verified? db key approval-store signed record?)
                 (= approval (current! config basis)) (permitted? config approval))
        approval))
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))))

(defn ^{:stratum 2} recheck!
  "After confirm!, recheck the signature and permission without acquiring another admission permit.
   The issuer independently checks the original intent before claiming and launching."
  [{:keys [tenant approval-store fence] :as config} approval]
  (lookup!
   #(let [key [:sandbox/orders-approval-v1 tenant (get-in approval [:admission :operation-id])]
          db (when (and (held? fence) (original? config approval)) (pinned approval-store))]
      (and (ledger/durable? db) (permitted? config approval)
           (verified? db key approval-store (statement config key approval) false)
           (permitted? config approval)))))

(comment (confirm! {} nil false))
