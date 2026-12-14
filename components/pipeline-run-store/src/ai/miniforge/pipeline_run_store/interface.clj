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
(ns ai.miniforge.pipeline-run-store.interface
  "API surface class 1 (internal EDN). What a pipeline run leaves behind so
   that it can go on after its process died. So far: the state of one run
   and the changes it goes through. These functions are pure, and each
   returns the next state or an anomaly."
  (:require
   [ai.miniforge.pipeline-run-store.schema :as schema]
   [ai.miniforge.pipeline-run-store.transition :as transition]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} RunState
  "The schema of a run's state."
  schema/RunState)

(defn ^{:stratum 0} begin
  "The state of a new run of an admitted plan, from {:plan :execution-id
   :implementation :pid :at}: every stage pending, and process `:pid` the
   owner, with epoch 1. `:implementation` is a map that says what runs it,
   which a later owner compares with its own."
  [run]
  (transition/begin run))

(defn ^{:stratum 0} take-over
  "`state` with process `:pid` as its owner and the next epoch, after the
   earlier owner died. A stage whose attempt was running goes back to
   pending when the attempt was recorded as repeatable. Otherwise it ends
   `:unknown`. When some stage has ended without completing, every pending
   stage is skipped. Refused for a run that has ended."
  [state owner]
  (transition/take-over state owner))

(defn ^{:stratum 0} running-attempt
  "The attempt running at stage `stage-id`, as `end-attempt` takes it, or
   nil when none is."
  [state stage-id]
  (transition/running-attempt state stage-id))

(defn ^{:stratum 0} start-attempt
  "`state` with the next attempt at stage `stage-id` running, from
   {:repeatable? :at}. `:repeatable?` says whether the stage may run again
   when nobody knows how this attempt ended. Refused unless the stage is
   pending and every stage it depends on has completed."
  [state stage-id start]
  (transition/start-attempt state stage-id start))

(defn ^{:stratum 0} end-attempt
  "`state` after `attempt` ended, from {:outcome :children :at}. The outcome
   is one of a stage outcome's kinds: `:succeeded`, `:transient-failure`,
   `:permanent-failure` or `:cancelled`. The `:children` of an attempt that
   succeeded join the run: each is a stage definition, and the stages that
   depend on the parent wait for it too. Once some stage has ended without
   completing, every pending stage is skipped, new children included.
   Refused for an attempt that is not the one running, nil included, and for
   a child the run already has."
  [state attempt end]
  (transition/end-attempt state attempt end))

(defn ^{:stratum 0} end-run
  "`state` ended with `:status`, one of `:completed`, `:partial`, `:failed`
   and `:cancelled`. Refused while a stage is pending or running, and as
   `:completed` or `:partial` unless every stage completed."
  [state end]
  (transition/end-run state end))

(comment
  (running-attempt {:run/stages {}} (random-uuid)))
