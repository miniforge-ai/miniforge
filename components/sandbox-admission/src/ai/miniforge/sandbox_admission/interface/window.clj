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
(ns ai.miniforge.sandbox-admission.interface.window
  "API surface class 1. Standalone containment on the pinned controller."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-admission.interface.containment :as containment]
   [ai.miniforge.sandbox-admission.lease-window :as window]
   [ai.miniforge.sandbox-admission.window-publication :as publication]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(defn ^{:stratum 0} receipt-buffer
  "Create a private in-memory queue before arming. Keep it even on refusal.
   Publish the oldest receipt outside the service fence. Reconcile after
   process loss. In-memory capture does not establish durable publication."
  []
  (window/buffer))

(defn ^{:stratum 0} pending
  "Read the oldest unpublished controller receipt without removing it."
  [receipts]
  (when (window/buffer? receipts)
    (peek (.get ^java.util.concurrent.atomic.AtomicReference receipts))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acknowledge!
  "After durable publication, remove only the exact oldest receipt.
   On contention, reread and retry with the original acknowledgement."
  [receipts receipt]
  (and (window/buffer? receipts) (plain? receipt) (window/acknowledge! receipts receipt)))

(def ^{:private true :stratum 1} ports?
  (m/validator
   [:and [:fn plain?]
    [:map {:closed true}
     [:controller [:and [:fn plain?] env/Controller]]
     [:expected [:and [:fn plain?] [:map [:ledger/kind [:= :file]]]]]
     [:acting [:and [:fn plain?] tenancy/ActingContext]]
     [:clock fn?] [:preview! fn?]
     [:receipts [:fn window/buffer?]] [:receipt-limit pos-int?]]]))

(defn ^{:stratum 1} publish!
  "Run one step from a dedicated consumer outside the service fence.
   Supply the protected ledger, expected store identity, custody and
   original fence. Use a private queue for this principal and lease.
   On :pending retain the queue and retry with the same installation.
   :published acknowledges one durable receipt. :idle is a snapshot,
   never proof of withdrawal, cleanup or complete history after restart."
  [ports receipts principal lease]
  (if (and (plain? ports) (window/buffer? receipts) (uuid? principal)
           (plain? lease) (m/validate env/Lease lease))
    (publication/publish! ports receipts principal lease)
    :pending))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} arm
  "Install a verified independent withdrawal decision before activation.
   Bind the original owner, session, installation, exact lease and pinned
   store under the service fence. Supply :receipts from receipt-buffer
   and a positive :receipt-limit. The limit fences use and renewal.
   Withdrawal must still capture receipts above the limit.
   Supply an idempotent preview stop for
   this generation. Check within-window? under that fence on every use,
   alongside current authorization. For a binding check use confirm-active!
   with the same target under the same fence. It performs the same fresh
   check and returns the exact lease with its effective access deadline
   or nil. Never cache that observation or use it to extend the lease.
   On expiry, revocation, release or
   authority loss call withdraw! even when checks fail. Retain its audit
   debt separately. Start closed on restart and reconcile before rearming."
  [ports target prior]
  (when (and (ports? ports) (plain? target) (plain? prior))
    (window/attach containment/arm ports target prior)))
