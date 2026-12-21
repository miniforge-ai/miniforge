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
(ns ai.miniforge.agent-environment-readiness.validation
  "Schema failures as invalid-input anomalies."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/agent-environment-readiness/messages/system.edn"
                              :agent-environment-readiness/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failure
  "nil when `value` conforms to `schema`, else an invalid-input anomaly of `subtype`."
  [subtype schema value]
  (when-not (m/validate schema value)
    (anomaly/sub-anomaly :invalid-input subtype (t subtype) {:explain (m/explain schema value)})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (failure :anomalies.agent-environment-readiness/invalid-evidence [:map] 1)
  :rcf)
