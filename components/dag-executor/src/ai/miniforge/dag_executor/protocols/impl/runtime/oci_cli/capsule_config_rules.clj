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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config-rules
  "capsule-git-config.edn, the data of the workspace git config check
   (`oci-cli.capsule-config`) and of the paths an acquire may name
   (`oci-cli.path-roots`), read once and checked against its schema."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private resource-path
  "The packaged data of the check."
  "config/dag-executor/runtime/capsule-git-config.edn")

(def ^{:stratum 0} schema
  "capsule-git-config.edn's shape. Closed, so a misspelled key fails the
   load instead of leaving its rule unset."
  [:map {:closed true}
   [:trusted-scopes [:set :string]]
   [:keys [:set :string]]
   [:branch-items [:set :string]]
   [:branch-remote :string]
   [:locks [:vector [:tuple :string :string]]]
   [:protocols [:vector :string]]
   [:allowed-protocols [:set :string]]
   [:selector-env [:set :string]]
   [:env [:map-of :string :string]]
   [:path-roots {:optional true} [:vector [:re #"^(/[^/:,]+)+$"]]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "VALUE when it matches `schema`; else throws, naming the resource."
  [value]
  (if (m/validate schema value)
    value
    (throw (ex-info (messages/t :oci/capsule-git-config-invalid)
                    {:config/resource resource-path}))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} rules
  "capsule-git-config.edn, read and checked on first use."
  (delay (checked (config/load-config-resource resource-path))))

(comment @rules)
