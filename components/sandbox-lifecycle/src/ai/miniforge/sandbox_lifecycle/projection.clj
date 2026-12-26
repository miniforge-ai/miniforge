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
(ns ai.miniforge.sandbox-lifecycle.projection
  "Accept the original minimal projection or the complete operation display
   fields. Keep the original action and request time through all updates."
  (:require
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]
   [malli.core :as m])
  (:import (java.time Instant)
           (java.time.format DateTimeParseException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]])

(defn- ^{:stratum 0} time? [x]
  (and (timestamp/utc x)
       (try (some? (Instant/parse x)) (catch DateTimeParseException _ false))))

(defn ^{:stratum 0} follows? [prior value event]
  (if prior
    (and (= (:action prior) (:action value))
         (= (:requestedAt prior) (:requestedAt value))
         (or (not (:action value))
             (and (not (pos? (compare (timestamp/utc (:changedAt prior)) (timestamp/utc (:changedAt value)))))
                  (or (not= (dissoc prior :changedAt) (dissoc value :changedAt))
                      (= (:changedAt prior) (:changedAt value))))))
    (or (not (:action value))
        (and (= "sandbox.requested" (get event "type"))
             (= (:action value) (get-in event ["payload" "action"]))
             (= (:requestedAt value) (get event "occurredAt"))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} fields?
  (m/validator
   [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
    [:map {:closed true}
     [:state [:and :string [:re #"\A[a-z][a-z0-9-]{0,63}\z"]]]
     [:environmentId {:optional true} Ref]
     [:action {:optional true} Ref] [:reasonCode {:optional true} Ref]
     [:requestedAt {:optional true} [:fn time?]] [:changedAt {:optional true} [:fn time?]]]]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} valid? [value]
  (when (fields? value)
    (let [{:keys [action requestedAt changedAt reasonCode]} value]
      (or (not (or action requestedAt changedAt reasonCode))
           (and action requestedAt changedAt
                (not (pos? (compare (timestamp/utc requestedAt) (timestamp/utc changedAt)))))))))
