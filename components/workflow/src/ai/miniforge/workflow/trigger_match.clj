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
(ns ai.miniforge.workflow.trigger-match
  "Trigger rules against events: whether a rule matches an event, and the
   workflow input a matching rule takes from it. `trigger` subscribes to
   the event stream and runs the workflows.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} event-value
  [event key]
  (or (get event key)
      (case key
        :repo (:pr/repo event)
        :branch (:pr/branch event)
        nil)))

(defn ^{:stratum 0} extract-input
  "Extract input from event using trigger's :input-from-event mapping."
  [trigger event]
  (when-let [mapping (get-in trigger [:run :input-from-event])]
    (reduce-kv
      (fn [acc k event-key]
        (assoc acc k (get event event-key)))
      {}
      mapping)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches-trigger?
  "Check if an event matches a trigger rule."
  [trigger event]
  (boolean
    (and (= (:on trigger) (:event/type event))
         (or (nil? (:repo trigger))
             (= (:repo trigger) (event-value event :repo)))
         (or (nil? (:branch-pattern trigger))
             (re-matches (re-pattern (:branch-pattern trigger))
                         (or (event-value event :branch) "")))
         (or (nil? (:match trigger))
             (every? (fn [[k v]]
                       (= v (event-value event k)))
                     (:match trigger))))))
