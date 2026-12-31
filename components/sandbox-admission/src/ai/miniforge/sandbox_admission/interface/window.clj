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
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} ports?
  (m/validator
   [:and [:fn plain?]
    [:map {:closed true}
     [:controller [:and [:fn plain?] env/Controller]]
     [:expected [:and [:fn plain?] [:map [:ledger/kind [:= :file]]]]]
     [:acting [:and [:fn plain?] tenancy/ActingContext]]
     [:clock fn?] [:preview! fn?]]]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} arm
  "Install a verified independent withdrawal decision before activation.
   Bind the original owner, session, installation, exact lease and pinned
   store under the service fence. Supply an idempotent preview stop for
   this generation. Check within-window? under that fence on every use,
   alongside current authorization. On expiry, revocation, release or
   authority loss call withdraw! even when checks fail. Retain its audit
   debt separately. Start closed on restart and reconcile before rearming."
  [ports target prior]
  (when (and (ports? ports) (plain? target) (plain? prior))
    (window/attach containment/arm ports target prior)))
