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
(ns ai.miniforge.job-service.config
  "Settings the service ships as EDN resources, each read under one
   top-level key and checked against its schema when it loads. A missing
   or malformed file, or a value that fails its schema, is a fault saying
   why."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.refusal :as refusal]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} read-edn
  "The value under `k` in the EDN `source` holds, or the `unreadable` fault
   when it is missing or not EDN. `source` is anything `slurp` reads."
  [source k unreadable]
  (try+
    (get (edn/read-string (slurp source)) k)
    (catch refusal/caught? _
      (let [data {:source (str source) :cause (:message &throw-context)}]
        (refusal/refusal :fault unreadable data)))))

(defn ^{:stratum 0} checked
  "`value` when it meets `schema`; else the `invalid` fault, explaining why."
  [schema invalid value]
  (if (m/validate schema value)
    value
    (let [explain (me/humanize (m/explain schema value))]
      (refusal/refusal :fault invalid {:explain explain}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} shipped
  "The setting under `k` in the classpath resource `resource`, checked
   against `schema`; else the `unreadable` or `invalid` fault."
  [resource k schema unreadable invalid]
  (anomaly/let-ok [found (read-edn (io/resource resource) k unreadable)]
    (checked schema invalid found)))

(comment
  (read-edn (java.io.StringReader. "{:k 1}") :k :anomalies.job-service/unreadable-ceilings)
  (checked [:int {:min 1}] :anomalies.job-service/invalid-ceilings 0))
