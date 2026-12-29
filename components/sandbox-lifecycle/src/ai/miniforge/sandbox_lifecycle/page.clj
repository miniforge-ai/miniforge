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
(ns ai.miniforge.sandbox-lifecycle.page
  "A single ordered page. Cross-page deduplication belongs to the subscriber."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.observation :as observation]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} retained? [events field]
  (let [values (drop-while nil? (map #(get % field) events))]
    (or (empty? values) (apply = values))))

(defn- ^{:stratum 0} contiguous? [scope after events]
  (every? true?
          (map (fn [position event]
                 (and (observation/valid? event)
                      (= position (get event "position"))
                      (= scope (select-keys event ["version" "tenantId" "operationId"]))))
               (iterate inc (inc after)) events)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode [scope after data]
  (try+
    ;; One page, one array, at most 100 events with one payload each.
    (let [{:strs [nextCursor events] :as doc} (document/read-object data 202)]
      (when (and (= 2 (count doc)) (string? nextCursor) (re-matches #"[A-Za-z0-9_-]{1,256}" nextCursor)
                 (vector? events) (<= (count events) 100)
                 (contiguous? scope after events)
                 (= (count events) (count (into #{} (map #(get % "eventId")) events)))
                 (retained? events "sourceEnvironmentId") (retained? events "environmentId"))
        doc))
    (catch Exception _ nil)))
