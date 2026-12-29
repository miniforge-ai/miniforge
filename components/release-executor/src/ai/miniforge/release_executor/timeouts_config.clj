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
(ns ai.miniforge.release-executor.timeouts-config
  "The release executor's git and gh deadlines, and the margin a PR's
   creation time is judged with (`:release-executor/pr-created-margin-ms`), read from
   config/release-executor/timeouts.edn and checked against
   `TimeoutsConfig` when this namespace loads."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-timeouts
  "Deadlines used for a key config/release-executor/timeouts.edn leaves out:
   the values that file ships with."
  {:release-executor/default-timeout-ms     (* 5 60 1000)
   :release-executor/config-list-timeout-ms (* 30 1000)
   :release-executor/pr-created-margin-ms   (* 5 60 1000)})

(def ^{:stratum 0} config-path
  "Classpath resource holding the release executor's deadlines."
  "config/release-executor/timeouts.edn")

(def ^{:stratum 0} TimeoutsConfig
  "Each deadline, and the PR creation margin, is a positive whole number
   of milliseconds."
  [:map
   [:release-executor/default-timeout-ms [:int {:min 1}]]
   [:release-executor/config-list-timeout-ms [:int {:min 1}]]
   [:release-executor/pr-created-margin-ms [:int {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-timeouts
  "The deadlines `config`, a parsed timeouts.edn, sets, with
   `default-timeouts` for a key it leaves out. Throws when a value fails
   `TimeoutsConfig`, so a bad deadline stops startup instead of reaching a
   git or gh call."
  [config]
  (m/coerce TimeoutsConfig (merge default-timeouts config)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} timeouts
  "The release executor's deadlines, from `config-path`. A missing or
   malformed file throws, as `config/load-config-resource` does."
  (configured-timeouts (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  timeouts
  (configured-timeouts {})
  :leave-this-here)
