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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.config
  "Validated provisioning limits for task worktrees."
  (:require [ai.miniforge.config.interface :as config]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource-path
  "Provisioning limits for linked task worktrees."
  "config/dag-executor/worktree.edn")

(def ^{:stratum 0} WorktreeConfig [:map [:submodule-timeout-ms pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} submodule-timeout-ms []
  (let [settings (config/load-config-resource resource-path)]
    (assert (m/validate WorktreeConfig settings) (str (m/explain WorktreeConfig settings)))
    (:submodule-timeout-ms settings)))
