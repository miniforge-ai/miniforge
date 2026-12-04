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
(ns ai.miniforge.agent-environment-kubernetes.interface
  "API surface class 1: settings for the Kubernetes provider of the
   agent-environment contract. The cluster context is always named in
   settings, never taken from kubectl's current context; each offered
   isolation level maps to a RuntimeClass, and a dedicated kernel never
   maps to the node default runtime."
  (:require
   [ai.miniforge.agent-environment-kubernetes.settings :as settings]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Settings
  "Provider settings: `:kubernetes/runtimes` maps each offered isolation
   level to its RuntimeClass (nil for the node default) and node selector."
  settings/Settings)

(defn ^{:stratum 0} default-settings
  "The shipped defaults: a digest-pinned image and the node-default runtime
   only. They name no context; add `:kubernetes/context` before use."
  []
  @settings/defaults)

(defn ^{:stratum 0} settings-failure
  "Nil when `settings` are valid, else an `invalid-settings` anomaly whose
   data explains the failure."
  [settings]
  (settings/failure settings))
