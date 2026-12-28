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
        ports [:and [:fn plain?]
               [:map {:closed true} [:clock fn?] [:execution! fn?] [:preview! fn?]]]]
    {:target? (m/validator target) :valid? (m/validator [:tuple target prior ports])}))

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

(comment (arm nil nil nil))
