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
(ns ai.miniforge.sandbox-admission.interface.containment
  "API surface class 1. In-process standalone containment under verified prior authority."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.sandbox-admission.containment :as containment]
   [ai.miniforge.sandbox-admission.withdrawal-debt :as debt]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [x]
  (and (map? x) (not (sorted? x)) (not (record? x))))

(def ^{:private true :stratum 0} cause? #{:expiry :revocation :release :authority-lost})

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} checks
  (let [instant [:fn #(instance? Instant %)]
        target [:and [:fn plain?]
                [:map {:closed true}
                 [:installation :uuid] [:environment :uuid] [:session :uuid]
                 [:lease [:and [:fn plain?] environment/Lease]]]]
        prior [:and [:fn plain?]
               [:map {:closed true}
                [:decision :uuid] [:target target] [:action [:= :withdraw-access]]
                [:issued instant] [:expires instant]]]
        address [:and [:fn plain?] [:map {:closed true} [:tenant :uuid] [:operation :uuid] [:event :uuid]]]
        status [:enum :applied :refused :unknown :unconfirmed]
        debt [:and [:fn plain?]
              [:map {:closed true} [:prior prior] [:audit [:= :pending]]
               [:execution status] [:preview status] [:trigger [:fn #(or (= :invalid %) (cause? %))]]]]
        evidence [:and [:fn plain?]
                  [:map {:closed true} [:address address] [:at instant] [:withdrawal debt]]]
        ports [:and [:fn plain?]
               [:map {:closed true} [:clock fn?] [:execution! fn?] [:preview! fn?]]]]
    {:address? (m/validator address) :evidence? (m/validator evidence)
     :target? (m/validator target) :valid? (m/validator [:tuple target prior ports])}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} arm
  "After verifying the independent decision, install one shared window before activation.
   Nil denies activation. Check within-window? under the dispatch fence for both paths
   and renewal. Still require current workload authority. On restart default to closed.
   On a verified trigger call withdraw! with the current binding, even during audit loss.
   Supply bounded, idempotent, generation-conditional stop functions. Persist the returned
   debt separately. The prior deadline limits access, never required withdrawal."
  [target prior ports]
  (let [{:keys [valid? target?]} checks]
    (when (valid? [target prior ports])
      (when-let [{:keys [close! within? withdraw!]} (containment/arm target prior ports)]
        {:within-window? (fn [x] (and (target? x) (within? x)))
         :withdraw! (fn [x cause]
                      (close!)
                      (if (cause? cause)
                        (withdraw! (when (target? x) x) cause)
                        (withdraw! nil :invalid)))}))))

(defn ^{:stratum 2} retain!
  "After withdrawal, store the private report under a stable tenant,
   operation and event UUID. Supply a pinned private file ledger and
   signing custody. Serialize writers. On :unknown reconcile all potentially
   live bindings before reactivation. Never delay withdrawal for this call."
  [ports address at withdrawal]
  (debt/retain! ports checks {:address address :at at :withdrawal withdrawal}))

(defn ^{:stratum 2} retry-audit!
  "Reopen the protected report under the same fence. Supply a trusted
   idempotent audit writer that acknowledges the exact private report as
   {:confirmed report} after durable publication. Never publish raw evidence
   to clients. The result describes audit only. No provider call is made."
  [ports address publish!]
  (debt/retry! ports checks address publish!))

(comment (arm nil nil nil))
