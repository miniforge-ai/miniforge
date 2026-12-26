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

(def ^{:stratum 0} WorktreeConfig
  [:map
   [:submodule-timeout-ms pos-int?]
   [:git-term-grace-ms pos-int?]
   [:strict-git-config [:vector {:min 1} [:re #"^[a-z][a-zA-Z0-9.]*=.*$"]]]])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settings []
  (let [loaded (config/load-config-resource resource-path)]
    (assert (m/validate WorktreeConfig loaded) (str (m/explain WorktreeConfig loaded)))
    loaded))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submodule-timeout-ms []
  (:submodule-timeout-ms (settings)))

(defn ^{:stratum 2} git-term-grace-ms
  "The SIGTERM wait of a provisioning git stopped at its deadline, so it
   removes its lock files before SIGKILL."
  []
  (:git-term-grace-ms (settings)))

(defn ^{:stratum 2} strict-git-config
  "The `<key>=<value>` git settings a provisioning git bounded by a
   deadline runs with, as `-c` options: no automatic gc or maintenance
   and no fsmonitor."
  []
  (:strict-git-config (settings)))
