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
   that it can go on after its process died.

   A store keeps one run per request key in a directory on this machine.
   `start-run!` and `resume-run!` return an owned run, which one process
   holds until it releases it or dies. `update-run!` changes its state by a
   function such as `#(start-attempt % stage-id start)`; those functions are
   pure, and each returns the next state or an anomaly. `end-attempt!` also
   stores what the stage produced, which `stage-result` reads back. No
   function here throws an I/O failure; it returns an anomaly."
  (:require
   [ai.miniforge.pipeline-run-store.schema :as schema]
   [ai.miniforge.pipeline-run-store.store :as store]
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
   pending and every stage it depends on has completed. Waiting until a
   stage's `:stage/retry-at` is up to the caller, who may have to start the
   stage sooner to end a run that was cancelled."
  [state stage-id start]
  (transition/start-attempt state stage-id start))

(defn ^{:stratum 0} end-attempt
  "`state` after `attempt` ended, from {:outcome :children :retry-at :at}.
   The outcome is one of a stage outcome's kinds: `:succeeded`,
   `:transient-failure`, `:permanent-failure` or `:cancelled`. The
   `:children` of an attempt that succeeded join the run: each is a stage
   definition, and the stages that depend on the parent wait for it too. An
   attempt with the outcome `:transient-failure` may have a `:retry-at`: its
   stage is then pending again, and the state keeps that time. Once some
   stage has ended without completing, every pending stage is skipped, new
   children included. Refused for an attempt that is not the one running,
   nil included, and for a child the run already has. This records no result
   for the attempt; `end-attempt!` does."
  [state attempt end]
  (transition/end-attempt state attempt end))

(defn ^{:stratum 0} end-run
  "`state` ended with `:status`, one of `:completed`, `:partial`, `:failed`
   and `:cancelled`. Refused while a stage is pending or running, and as
   `:completed` or `:partial` unless every stage completed."
  [state end]
  (transition/end-run state end))

(defn ^{:stratum 0} open-store
  "The run store in directory `dir`, a path or a File. Nothing is created
   before the first run starts; its directories are then private to their
   owner where the file system has such permissions."
  [dir]
  (store/open dir))

(defn ^{:stratum 0} run-state
  "The state of run `run-id`, a plan's `:plan/run-id`, nil when `store` has
   none, or an anomaly when it cannot be read. It needs no ownership."
  [store run-id]
  (store/run-state store run-id))

(defn ^{:stratum 0} start-run!
  "Begin a run from {:plan :implementation :replace?} and return it, owned
   by this process. A `:conflict` anomaly when a process owns the run
   already, or when `store` has an unfinished execution of it and
   `:replace?` is not true. A run that has ended, or that never started a
   stage, is replaced, and the replaced run's results are deleted."
  [store run]
  (store/start! store run))

(defn ^{:stratum 0} resume-run!
  "Own the unfinished run of `:plan` after its process died, as `take-over`
   leaves it, and return it. A `:conflict` anomaly when a process owns it
   still, when it has ended, or when it was started from another `:plan` or
   by another `:implementation`; a `:not-found` one when `store` has none."
  [store run]
  (store/resume! store run))

(defn ^{:stratum 0} update-run!
  "Replace the state of `owned` by `(f state)`, and return the new state
   once it is on disk. When `f` refuses, or the write does, return that
   anomaly and leave the state as it was. An owner that released the run, or
   lost it, gets a `:conflict`."
  [owned f]
  (store/update! owned f))

(defn ^{:stratum 0} end-attempt!
  "End `attempt`, the one running in `owned`, from {:result :outcome
   :children :retry-at :at}, and return the new state. `:result` is the map
   that the stage produced. It is on disk before the state says that the
   attempt ended, so a later owner finds what every ended stage produced.
   Refused as `end-attempt` and `update-run!` refuse, and with an
   `:invalid-input` anomaly when the result does not read back from EDN as
   it was."
  [owned attempt end]
  (store/end-attempt! owned attempt end))

(defn ^{:stratum 0} stage-result
  "The `:result` that the last attempt at stage `stage-id` ended with, or
   nil when `state` records none. An `:unavailable` anomaly when `store`
   cannot read it, or has another one than `state` recorded."
  [store state stage-id]
  (store/stage-result store state stage-id))

(defn ^{:stratum 0} ended-results
  "What each stage of `owned` that ended left behind, in the order they
   ended: [[stage-id result] ...], a nil result for a stage that ended
   `:unknown`. An anomaly, as `stage-result` gives it, when one cannot be
   read."
  [owned]
  (store/ended-results owned))

(defn ^{:stratum 0} current-state
  "The state of `owned` as it was last written."
  [owned]
  (store/current-state owned))

(defn ^{:stratum 0} release-run!
  "Stop owning the run. If it has not ended, it can then be resumed."
  [owned]
  (store/release! owned))

(comment
  (running-attempt {:run/stages {}} (random-uuid)))
