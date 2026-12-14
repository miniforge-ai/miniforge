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
(ns ai.miniforge.job-service.ceiling
  "The most a submit may ask for of each limit in its `resources`, read
   from `config/job-service/ceilings.edn` and checked when it loads. A
   limit above its ceiling is refused, never lowered."
  (:require
   [ai.miniforge.job-service.config :as config]
   [ai.miniforge.job-service.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-service/ceilings.edn")

(def ^{:stratum 0} Ceilings
  "A ceiling for every limit a SubmitRequest's `resources` can name."
  [:map {:closed true}
   [:cpu-millicores pos-int?]
   [:memory-mib pos-int?]])

(defn ^{:stratum 0} above
  "Nil when no limit in `resources` is above its ceiling; else
   `above-ceiling`, naming each limit asked for over its ceiling."
  [ceilings resources]
  (let [over (into {} (filter (fn [[limit asked]] (> asked (get ceilings limit)))) resources)]
    (when (seq over)
      (refusal/error :invalid-input :anomalies.job-service/above-ceiling :invalid-request
                     {:resources over :ceilings (select-keys ceilings (keys over))}))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} shipped
  "The shipped ceilings, or their load fault."
  (config/shipped resource :job-service/ceilings Ceilings
                  :anomalies.job-service/unreadable-ceilings :anomalies.job-service/invalid-ceilings))

(comment
  shipped
  (above shipped {:cpu-millicores 64000 :memory-mib 512}))
