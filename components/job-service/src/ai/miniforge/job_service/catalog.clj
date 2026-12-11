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
(ns ai.miniforge.job-service.catalog
  "How many workflows the service's catalog may hold, read from
   `config/job-service/catalog.edn` and checked when it loads. Discovery
   asks the Authorizer once per workflow, so the cap bounds the calls one
   discovery request makes."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.config :as config]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-service/catalog.edn")

(def ^{:stratum 0} default-max-workflows
  "The cap when the config leaves `:max-workflows` out. The active value
   comes from `:max-workflows` in `resource`."
  100)

(def ^{:stratum 0} Catalog
  "CLOSED. The catalog settings; `:max-workflows`, a positive int, may be
   left out."
  [:map {:closed true}
   [:max-workflows {:optional true} pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settings
  "The catalog settings under `:job-service/catalog` in the EDN `source`,
   `:max-workflows` defaulting to `default-max-workflows`; else the
   `unreadable-catalog` or `invalid-catalog` fault."
  [source]
  (anomaly/let-ok [found (config/read-edn source :job-service/catalog :anomalies.job-service/unreadable-catalog)
                   valid (config/checked Catalog :anomalies.job-service/invalid-catalog found)]
    (merge {:max-workflows default-max-workflows} valid)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} shipped
  "The shipped catalog settings, or their load fault."
  (settings (io/resource resource)))

(comment
  shipped
  (settings (java.io.StringReader. "{:job-service/catalog {}}"))
  (settings (java.io.StringReader. "{:job-service/catalog {:max-workflows 0}}")))
