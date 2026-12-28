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
(ns ai.miniforge.sandbox-data.interface.dispatch
  "API surface class 1. Recheck the approved orders plan for a standalone create."
  (:require
   [ai.miniforge.sandbox-data.dispatch :as dispatch]
   [ai.miniforge.sandbox-data.interface :as data]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} closed [& entries]
  [:and [:fn #(and (map? %) (not (sorted? %)) (not (record? %)))]
   (into [:map {:closed true}] entries)])

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]
        instant [:fn #(instance? Instant %)]
        scope (closed [:environment/tenant-id :uuid] [:environment/task-id :uuid] [:environment/run-id :uuid])
        request (closed [:key [:and :string [:re #"\A[A-Za-z0-9_-]{1,128}\z"]]]
                        [:version [:= "1.0"]] [:plan-ref [:= "orders"]] [:plan-digest digest])
        basis (closed [:scope scope] [:operation-id :uuid] [:correlation :uuid] [:request request])
        approval (closed [:admission basis] [:principal :uuid] [:target :uuid] [:policy [:= :allow]]
                         [:admitted-at instant] [:expires-at instant] [:policy-revision pos-int?] [:policy-hash digest])]
    (m/validator [:tuple basis approval instant])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-orders
  "Supply the live provision input, protected approval with original
   admission time, fresh target observations and current service time.
   The caller must authenticate the approval, principal, policy and
   target under the authority lock. Nil withholds dispatch. A match
   grants no permission to provision."
  [basis approval input now]
  (when (and (valid? [basis approval now]) (= basis (:admission approval)))
    (let [resolved (data/local-orders input (get-in basis [:request :plan-digest]))]
      (when (:workspace resolved)
        (dispatch/placement approval resolved now)))))
