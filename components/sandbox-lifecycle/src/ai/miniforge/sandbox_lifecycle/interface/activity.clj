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
(ns ai.miniforge.sandbox-lifecycle.interface.activity
  "API surface class 1 for authorized local activity reads.
   API surface class 2 for decoding the first-party JSON activity page."
  (:require
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-lifecycle.activity :as activity]
   [ai.miniforge.sandbox-lifecycle.activity-response :as wire]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(def ^{:private true :stratum 0} scope?
  (m/validator
   [:map {:closed true} [:tenant :uuid] [:environment :uuid] [:principal :uuid] [:session :uuid]
    [:caller [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]
    [:authorization [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]))

(defn ^{:stratum 0} decode
  "API surface class 2. Check an authenticated page for the requested local environment."
  [id cursor limit data]
  (when (and (string? id) (or (nil? cursor) (string? cursor))
             (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
    (wire/decode id cursor data)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read!
  "Under one authority lock supply a bounded, complete, append-ordered
   snapshot of authenticated target observations. Recompute the scope from
   current relationships. Check the environment and each observation,
   including operation visibility. A changed visible prefix requires a
   fresh timeline. This view cannot establish operation continuity."
  [ports scope token limit]
  (if (and (plain? ports) (plain? scope) (scope? scope)
           (every? fn? (map ports [:environment! :load! :event!]))
           (satisfies? protocol/KeyCustody (:custody ports))
           (pos-int? (:scan-limit ports)) (pos-int? limit) (<= limit 32))
    (activity/read! ports scope token limit)
    :unavailable))

(comment (read! {} {} nil 1))
