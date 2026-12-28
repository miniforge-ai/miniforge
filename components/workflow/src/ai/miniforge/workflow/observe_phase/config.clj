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
(ns ai.miniforge.workflow.observe-phase.config
  "Configuration schemas and loaders for the Observe phase."
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; Config loading + defaults
(def ^{:stratum 0} ObservePhaseDefaults
  [:map
   [:agent {:optional true} [:maybe keyword?]]
   [:gates [:vector keyword?]]
   [:budget [:map
             [:tokens nat-int?]
             [:iterations pos-int?]
             [:time-seconds pos-int?]]]])

(def ^{:stratum 0} ObserveMonitorConfig
  [:map
   [:worktree-path :string]
   [:self-author [:maybe :string]]
   [:generate-fn {:optional true} any?]
   [:event-bus {:optional true} any?]
   [:logger {:optional true} any?]
   [:poll-interval-ms nat-int?]
   [:max-fix-attempts-per-comment pos-int?]
   [:max-total-fix-attempts-per-pr pos-int?]
   [:abandon-after-hours pos-int?]])

(defn- ^{:stratum 0} validate!
  [result-schema value]
  (schema/validate result-schema value))

(defn- ^{:stratum 0} load-monitor-defaults
  []
  (pr-lifecycle/monitor-defaults))

(defn- ^{:stratum 0} present-overrides
  [overrides]
  (into {} (remove (comp nil? val)) overrides))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ObservePhaseConfig
  [:map
   [:observe/phase-defaults ObservePhaseDefaults]])

(defn ^{:stratum 1} resolve-monitor-config
  [ctx logger generate-fn event-bus]
  (let [worktree-path (or (get-in ctx [:execution/worktree-path])
                          (get-in ctx [:worktree-path]))
        shared-defaults (load-monitor-defaults)]
    (validate!
     ObserveMonitorConfig
     (merge shared-defaults
            {:worktree-path worktree-path
             :self-author (or (get-in ctx [:execution/self-author])
                              (get-in ctx [:config :github/self-author])
                              (:self-author shared-defaults)
                              ;; Default to the authenticated gh login so the
                              ;; monitor loop can find PRs this instance opened
                              ;; when no self-author is configured. Without this,
                              ;; poll-open-prs filters by a nil author and finds
                              ;; nothing.
                              (pr-lifecycle/current-github-login worktree-path))
             :generate-fn generate-fn
             :event-bus event-bus
             :logger logger}
            (present-overrides
             {:poll-interval-ms (get-in ctx [:config :pr-monitor/poll-interval-ms])
              :max-fix-attempts-per-comment
              (get-in ctx [:config :pr-monitor/max-fix-attempts-per-comment])
              :max-total-fix-attempts-per-pr
              (get-in ctx [:config :pr-monitor/max-total-fix-attempts-per-pr])
              :abandon-after-hours
              (get-in ctx [:config :pr-monitor/abandon-after-hours])})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-observe-phase-config
  []
  (->> (config/load-config-resource
        "config/workflow/observe-phase.edn"
        [:observe/phase-defaults]
        {:hint "Add components/workflow/resources to your classpath"})
       (validate! ObservePhaseConfig)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (load-observe-phase-config)
  (present-overrides {:self-author nil :logger :example})

  :leave-this-here)
