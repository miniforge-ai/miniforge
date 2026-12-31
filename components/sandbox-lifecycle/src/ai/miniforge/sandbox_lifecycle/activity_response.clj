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
(ns ai.miniforge.sandbox-lifecycle.activity-response
  "Validate one environment activity response without treating it as an operation stream."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.registry :as registry]
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} page?
  (let [id [:and [:string {:min 36 :max 36}] [:fn #(= % (str (parse-uuid %)))]]
        event [:map {:closed true} ["eventId" id] ["operationId" id]
               ["occurredAt" [:fn timestamp/utc]] ["type" [:fn #(contains? registry/validators %)]]]]
    (m/validator
     [:map {:closed true}
      ["environmentId" id] ["events" [:vector {:max 32} event]]
      ["nextCursor" [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode [id cursor data]
  (try+
    (let [page (document/read-object data 34)
          events (get page "events")
          next-token (get page "nextCursor")]
      (when (and (page? page) (= id (get page "environmentId"))
                 (= (count events) (count (into #{} (map #(get % "eventId")) events)))
                 (or (nil? cursor) (= (empty? events) (= next-token cursor))))
        page))
    (catch Exception _ nil)))
