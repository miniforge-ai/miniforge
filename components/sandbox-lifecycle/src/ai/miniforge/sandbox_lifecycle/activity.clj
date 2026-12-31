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
(ns ai.miniforge.sandbox-lifecycle.activity
  "Project one bounded, authorized timeline from authenticated observations."
  (:require
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.observation :as observation]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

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
  [{:keys [custody scan-limit environment! load! event!]} scope token limit]
  (try+
    (let [decision (environment! scope)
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
