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
(ns ai.miniforge.pipeline-run-store.schema
  "Malli schema for what the store keeps of one pipeline run: its admitted
   plan, who owns it, and what became of each stage. The records that the
   stages produced are not part of it."
  (:require
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-run-store.stage-schema :as stage]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} state-version
  "The run-state format this code writes and reads."
  1)

(def ^{:stratum 0} run-end-statuses
  "The statuses a run can end with."
  #{:completed :partial :failed :cancelled})

(def ^{:stratum 0} Owner
  "The process that owns a run. Each new owner has the next epoch."
  [:map {:closed true}
   [:owner/epoch pos-int?]
   [:owner/pid pos-int?]
   [:owner/claimed-at stage/InstantValue]])

(def ^{:stratum 0} valid-plan? (m/validator plan/AdmittedPlan))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} RunState
  "Everything needed to go on with a run after its process died, except its
   stages' results. `:run/implementation` is what the caller says ran it.
   `:run/ended-stages` lists the stages that ended, in that order."
  [:map {:closed true}
   [:run/state-version [:= state-version]]
   [:run/execution-id :uuid]
   [:run/plan plan/AdmittedPlan]
   [:run/implementation :map]
   [:run/status (into [:enum :running] run-end-statuses)]
   [:run/owner Owner]
   [:run/created-at stage/InstantValue]
   [:run/ended-at {:optional true} stage/InstantValue]
   [:run/stages [:map-of :uuid stage/StageState]]
   [:run/ended-stages [:vector :uuid]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} valid-state? (m/validator RunState))

(comment
  (valid-state? {:run/state-version state-version}))
