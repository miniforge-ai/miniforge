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
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.refusal :as refusal]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-service/ceilings.edn")

(def ^{:stratum 0} Ceilings
  "A ceiling for every limit a SubmitRequest's `resources` can name."
  [:map {:closed true}
   [:cpu-millicores pos-int?]
   [:memory-mib pos-int?]])

(defn ^{:stratum 0} read-ceilings
  "The ceilings `source` holds, or an `unreadable-ceilings` fault when it is
   missing or not EDN. `source` is anything `slurp` reads."
  [source]
  ;; `Object` also matches ex-info under try+; an Error is left to propagate.
  (try+
   (:job-service/ceilings (edn/read-string (slurp source)))
   (catch Error _ (throw+))
   (catch Object _
     (let [data {:source (str source) :cause (ex-message (:throwable &throw-context))}]
       (refusal/refusal :fault :anomalies.job-service/unreadable-ceilings data)))))

(defn ^{:stratum 0} above
  "Nil when no limit in `resources` is above its ceiling; else
   `above-ceiling`, naming each limit asked for over its ceiling."
  [ceilings resources]
  (let [over (into {} (filter (fn [[limit asked]] (> asked (get ceilings limit)))) resources)]
    (when (seq over)
      (refusal/error :invalid-input :anomalies.job-service/above-ceiling :invalid-request
                     {:resources over :ceilings (select-keys ceilings (keys over))}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  [ceilings]
  (if (m/validate Ceilings ceilings)
    ceilings
    (let [explain (me/humanize (m/explain Ceilings ceilings))]
      (refusal/refusal :fault :anomalies.job-service/invalid-ceilings {:explain explain}))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} shipped
  "The shipped ceilings, or their load fault."
  (anomaly/let-ok [found (read-ceilings (io/resource resource))] (checked found)))

(comment
  shipped
  (above shipped {:cpu-millicores 64000 :memory-mib 512})
  (checked {:cpu-millicores 0 :memory-mib 512}))
