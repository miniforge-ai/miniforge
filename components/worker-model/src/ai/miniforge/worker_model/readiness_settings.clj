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
(ns ai.miniforge.worker-model.readiness-settings
  "Bounds on the hosted authority's readiness probe. The shipped values are in
   `readiness.edn`. A caller of `hosted-authority` may override the wait."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.schema :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/worker-model/readiness.edn")

(defn- ^{:stratum 0} invalid
  "The anomaly for settings from SOURCE that have ERRORS."
  [source errors]
  (anomaly/sub-anomaly :unavailable :anomalies.worker-model/readiness-settings-invalid
                       (binding/t :anomalies.worker-model/readiness-settings-invalid)
                       {:config/resource source :errors errors}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parsed
  "The settings in the EDN at `url`, or an anomaly when it cannot be read or
   is not EDN. A plain `try`: this component has no slingshot dependency
   (dewey 211, exemption 1)."
  [url]
  (try
    (:worker-model/readiness (edn/read-string (slurp url)))
    (catch Exception e
      (invalid resource {:config/edn [(ex-message e)]}))))

(defn ^{:stratum 1} validated
  "`settings`, or an anomaly whose `:errors` name each invalid key."
  [settings]
  (if-let [explanation (m/explain schema/readiness-settings settings)]
    (invalid resource (me/humanize explanation))
    settings))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} defaults
  "The shipped settings, read and validated once, or the anomaly `parsed` or
   `validated` gives."
  (delay (anomaly/let-ok [settings (parsed (io/resource resource))]
           (validated settings))))
