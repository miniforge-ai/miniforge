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
(ns ai.miniforge.pr-lifecycle.fix-target-rules
  "The address rules of the fix loop's git commands that reach the PR
   repository, read from config/pr-lifecycle/fix-target.edn and checked
   against `TargetRules` when this namespace loads: the transports with
   their default ports, and the http settings those commands may read."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding the address rules."
  "config/pr-lifecycle/fix-target.edn")

(def ^{:stratum 0} default-schemes
  "Transports and default ports used when fix-target.edn leaves
   :fix-target/schemes out: https 443 and ssh 22, the values that file
   ships with."
  {"https" 443 "ssh" 22})

(def ^{:stratum 0} default-http-variables
  "The http variables allowed when fix-target.edn leaves
   :fix-target/http-variables out: none, so every http setting is refused."
  [])

(def ^{:stratum 0} TargetRules
  "The shape of fix-target.edn, and no other key: at least one transport,
   https or ssh, each with a port, and http variable names as git lists
   them, lowercase."
  [:map {:closed true}
   [:fix-target/schemes [:map-of {:min 1} [:enum "https" "ssh"] [:int {:min 1 :max 65535}]]]
   [:fix-target/http-variables [:vector [:re #"\A[a-z][a-z0-9-]*\z"]]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked-rules
  "`config`, a parsed fix-target.edn, with `default-schemes` and
   `default-http-variables` for the keys it leaves out, when it fits
   `TargetRules`; else throws, so a bad file stops startup instead of
   reaching a check."
  [config]
  (m/coerce TargetRules (merge {:fix-target/schemes default-schemes
                                :fix-target/http-variables default-http-variables}
                               config)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} rules
  "The address rules from `config-path` (`checked-rules`). A missing or
   malformed file throws, as `config/load-config-resource` does."
  (checked-rules (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (:fix-target/schemes rules)
  :leave-this-here)
