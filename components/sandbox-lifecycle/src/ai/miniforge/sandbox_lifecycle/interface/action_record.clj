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
(ns ai.miniforge.sandbox-lifecycle.interface.action-record
  "API surface class 1. Private orders reset and clone intent records."
  (:require
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-lifecycle.action-record :as record]
   [ai.miniforge.sandbox-lifecycle.action-result :as result]
   [ai.miniforge.sandbox-lifecycle.result-store :as results]
   [ai.miniforge.sandbox-lifecycle.inspection-schema :as schema])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [x]
  (and (map? x) (not (record? x)) (not (sorted? x))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ready? [{:keys [actor expected directory policy-revision custody fence read! approve! plan-digest]}]
  (let [{:keys [session caller principal snapshot]} (when (plain? actor) actor)]
    (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
         (not (.isInterrupted (Thread/currentThread)))
         (string? directory) (.isAbsolute (java.io.File. ^String directory))
         (plain? expected) (= :file (:ledger/kind expected)) (satisfies? protocol/KeyCustody custody)
         (fn? read!) (fn? approve!) (fn? (:clock actor)) (fn? (:checker actor))
         (uuid? session) (string? caller) (re-matches #"[A-Za-z0-9_-]{1,256}" caller)
         (plain? principal) (= :human (:principal/kind principal)) (uuid? (:principal/id principal))
         (plain? snapshot) (uuid? (:tenant snapshot)) (= (:tenant snapshot) (:principal/tenant-id principal))
         (plain? (:controllers snapshot)) (uuid? (get-in snapshot [:controllers (:principal/id principal)]))
         (pos-int? (:revision snapshot)) (pos-int? policy-revision) (= policy-revision (:mapping-revision snapshot))
         (string? plan-digest) (re-matches #"[a-f0-9]{64}" plan-digest))))

(defn- ^{:stratum 1} journal? [journal]
  (and (plain? journal) (plain? (:expected journal)) (= :file (get-in journal [:expected :ledger/kind]))
       (string? (:directory journal)) (.isAbsolute (java.io.File. ^String (:directory journal)))
       (instance? java.util.concurrent.Semaphore (:gate journal))
       (satisfies? protocol/KeyCustody (:custody journal))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record!
  "Under one service fence supply authenticated local authority, the
   original plan digest and the decoded request. For new intents approve!
   must check all additional rights including data and destination access.
   On every call read! must authorize the operation and referenced objects.
   Each takes the live actor and internal record. A UUID identifies a saved
   request only. Publish its journal before acceptance and reauthorize
   separately before any effect. A retry cannot claim dispatch."
  [ports id row request]
  (let [action (schema/resolve-action id request)]
    (cond
      (not (#{:sandbox/reset :sandbox/clone} action)) :invalid
      (not (and (plain? ports) (ready? ports))) :unavailable
      :else (record/submit! ports id row request action nil))))

(defn ^{:stratum 2} admit!
  "Same trusted inputs as record!. Require the protected journal and
   confirm the original request observation before returning the ID."
  [ports journal id row request]
  (let [action (schema/resolve-action id request)]
    (cond
      (not (#{:sandbox/reset :sandbox/clone} action)) :invalid
      (not (and (journal? journal) (plain? ports) (ready? ports))) :unavailable
      :else (record/submit! ports id row request action journal))))

(defn ^{:stratum 2} readable!
  "Confirm an authorized operation ID under the same lock as replay."
  [ports journal op]
  (if (and (uuid? op) (journal? journal) (plain? ports) (ready? ports))
    (let [result (record/authorized! ports journal op)]
      (if (map? result) op result))
    :unavailable))

(defn ^{:stratum 2} pending!
  "Under the service lock, confirm a single admitted request
   and its current environment. Supply live independent access checks.
   No dispatch claim is made. Require exclusive effect ownership and
   separately check target state and remaining authority before any use."
  [ports journal row op]
  (when (and (uuid? op) (plain? row) (plain? (:object row)) (journal? journal) (plain? ports) (ready? ports))
    (record/confirm! ports journal row op :inspect)))

(defn ^{:stratum 2} claim!
  "Under the same authority lock, reserve one controller attempt. A
   missing result never permits dispatch. Reconcile a lost result from
   durable state. Before any effect independently recheck the live
   target, remaining authority and action-specific preconditions."
  [ports journal row op]
  (when (and (uuid? op) (plain? row) (plain? (:object row)) (journal? journal) (plain? ports) (ready? ports))
    (record/confirm! ports journal row op :claim)))

(defn ^{:stratum 2} claimed!
  "Recheck the current binding for an already claimed action. Only
   the original exclusive worker may continue an attempt. Recovery
   can observe or reconcile but never infer a new dispatch right."
  [ports journal row op]
  (when (and (uuid? op) (plain? row) (plain? (:object row)) (journal? journal) (plain? ports) (ready? ports))
    (record/confirm! ports journal row op :claimed)))

(defn ^{:stratum 2} complete!
  "Under exclusive ownership and the service lock, supply a trusted
   independent observer. Reconfirm the immutable result, both objects
   and permissions on every step. No access or dispatch is granted."
  [ports journal row op step]
  (when (and (#{:begin :observe :finish} step) (uuid? op) (plain? row) (plain? (:object row))
             (journal? journal) (plain? ports) (ready? ports) (fn? (get-in ports [:actor :confirm!]))
             (fn? (:observe-result! ports)))
    (result/complete! ports journal row op step)))

(defn ^{:stratum 2} receipt!
  "For trusted local readers under the service fence. Confirm a protected
   final observation against the signed request and journal. Supply an
   independent, read-only :observe-result! and require current access to
   both objects. No dispatch or mutation approval is granted."
  [ports journal op]
  (when (and (uuid? op) (journal? journal) (plain? ports) (ready? ports) (fn? (:observe-result! ports)))
    (result/receipt! ports journal op)))

(defn ^{:stratum 2} retain-result!
  "Under the service fence, before journal completion, verify and retain
   one independent observation of a claimed action. Supply observe-result!
   from a trusted verifier and confirm-result! returning :allow for the
   actor, item and proof only after checking current access to both objects
   and the exact independent evidence. Never infer a new dispatch right."
  [ports journal row op]
  (when (and (uuid? op) (plain? row) (plain? (:object row)) (journal? journal) (plain? ports)
             (ready? ports) (fn? (:observe-result! ports)) (fn? (:confirm-result! ports)))
    (results/retain! ports journal row op)))

(defn ^{:stratum 2} retained-result!
  "Read-only observer for complete! and receipt! under the original fence.
   Supply a fresh confirm-result! with the same obligations as retain-result!.
   Missing evidence must stay unavailable on restart."
  [ports journal item]
  (when (and (plain? item) (uuid? (:operation-id item)) (journal? journal) (plain? ports)
             (ready? ports) (fn? (:confirm-result! ports)))
    (results/recover! ports journal item)))

(comment (record! {} nil nil nil))
