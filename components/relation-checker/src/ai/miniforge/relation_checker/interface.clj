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
(ns ai.miniforge.relation-checker.interface
  "Versioned authorization on trusted Sandbox objects. Jobs retains its own closed ports."
  (:require
   [ai.miniforge.relation-checker.core :as core]
   [ai.miniforge.relation-checker.schema :as schema]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invalid-shape [policy]
  ;; Never forward raw Malli errors. Map keys may contain issuer and group labels.
  (let [[section k i] (-> (m/explain schema/Policy policy) :errors first :in)]
    (case section
      :sets (cond-> {:reason :invalid-set} (m/validate schema/Pin k) (assoc :pin k))
      :limits (cond-> {:reason :invalid-limit} (#{:work :fan-out :depth} k) (assoc :limit k))
      :bindings (cond-> {:reason :invalid-binding}
                  (and (map? (:bindings policy)) (contains? (:bindings policy) k))
                  (assoc :group-index (.indexOf (vec (keys (:bindings policy))) k))
                  (nat-int? i) (assoc :binding-index i))
      {:reason :invalid-policy})))

(defn ^{:stratum 0} visible
  "Filter a bounded batch of stored objects before exposing rows, events or totals.
   Check discovery for projects and read access for all other resources.
   Use a fresh protected snapshot for each page and watch delivery. A failed
   activation or unavailable authority exposes no objects."
  [checker snapshot principal objects]
  (core/visible checker snapshot principal objects))

(defn ^{:stratum 0} page
  "Page a stable ordered batch of distinct records after checking current access.
   Keep :next in protected server state bound to this collection. Never accept
   caller-supplied continuation data. A stale continuation returns nil."
  [checker snapshot principal objects limit continuation]
  (core/page checker snapshot principal objects limit continuation))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} activate
  "Compile a trusted policy revision or return an invalid-input anomaly.
   Keep diagnostics private to the publisher. Group and binding indexes are
   zero-based in the submitted map iteration order and binding vector.
   The returned function takes a current tenant snapshot, authenticated principal,
   action and stored object. Only :allow permits a relationship check to pass.
   :deny and :indeterminate both withhold access. The identity adapter must supply
   complete verified memberships and current controller bindings at each use."
  [policy]
  (if (m/validate schema/Policy policy)
    (core/activate policy)
    (core/refusal (invalid-shape policy))))

(comment
  (activate {}))
