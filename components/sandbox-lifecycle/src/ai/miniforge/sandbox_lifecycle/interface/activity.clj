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
  "API surface class 1. A separate authorized environment timeline."
  (:require
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.observation :as observation]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(def ^{:private true :stratum 0} scope?
  (m/validator
   [:map {:closed true} [:tenant :uuid] [:environment :uuid] [:principal :uuid] [:session :uuid]
    [:caller [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]
    [:authorization [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]))

(defn- ^{:stratum 0} page [custody scope visible token limit]
  (let [start (if (nil? token) 0 (cursor/resume-activity custody scope visible token))
        end (when (int? start) (min (count visible) (+ start limit)))
        next-token (when end (cursor/activity custody scope visible end))]
    (cond
      (nil? start) :invalid
      (nil? next-token) :unavailable
      :else {"environmentId" (str (:environment scope))
             "events" (subvec visible start end) "nextCursor" next-token})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} collect [event! scope items event]
  (let [valid (and (plain? event) (plain? (get event "payload"))
                   (= (str (:tenant scope)) (get event "tenantId"))
                   (= (str (:environment scope)) (get event "environmentId"))
                   (observation/valid? event))]
    (case (when valid (event! scope event))
      :allow (conj items (select-keys event ["eventId" "operationId" "occurredAt" "type"]))
      :deny items
      (reduced nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read!
  "Under one authority lock supply a bounded, complete, append-ordered
   snapshot of authenticated target observations. Recompute the scope from
   current relationships. Check the environment and each observation,
   including operation visibility. A changed visible prefix requires a
   fresh timeline. This view cannot establish operation continuity."
  [{:keys [custody scan-limit environment! load! event!]} scope token limit]
  (try+
    (let [ready (and (plain? scope) (scope? scope) (every? fn? [environment! load! event!])
                     (satisfies? protocol/KeyCustody custody) (pos-int? scan-limit)
                     (pos-int? limit) (<= limit 32))
          decision (when ready (environment! scope))
          events (when (= :allow decision) (load! scope))
          items (when (and (vector? events) (<= (count events) scan-limit))
                  (reduce (partial collect event! scope) [] events))
          result (when (and items (= (count items) (count (into #{} (map #(get % "eventId")) items))))
                   (page custody scope items token limit))]
      (case (if (= :allow decision) (environment! scope) decision)
        :deny :not-found
        :allow (or result :unavailable)
        :unavailable))
    (catch java.io.IOException _ :unavailable)))

(comment (read! {} {} nil 1))
