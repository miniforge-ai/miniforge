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
(ns ai.miniforge.phase.status
  "Phase status: the status a phase result map carries, the predicates
   that judge it, and the status an agent's result gives a phase."
  (:require [ai.miniforge.phase.status-fields :as fields]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} already-done-statuses
  "Statuses indicating work is already complete — neutral outcome."
  #{:already-satisfied :already-implemented})

(defn ^{:stratum 0} determine-phase-status
  "Determine phase status from agent result status, iteration count, and budget.

   Arguments:
   - agent-status: The :status from the agent result (:success, :error, etc.)
   - iterations: Current iteration count
   - max-iterations: Maximum allowed iterations

   Returns: :completed, :retrying, or :failed"
  [agent-status iterations max-iterations]
  (cond
    (= :success agent-status) :completed
    (and (= :error agent-status)
         (< iterations max-iterations)) :retrying
    (= :error agent-status) :failed
    (not= :success agent-status) :failed
    :else :completed))

(defn ^{:stratum 0} extract-status
  "Extract a normalized phase status keyword from a map.

   Inner agent failures take precedence over an outer interceptor status of
   :completed so the workflow machine cannot advance on agent errors."
  [m]
  (let [status (fields/outer-status m)]
    (if (fields/completed-with-inner-failure? m)
      :failed
      status)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} succeeded?
  "Check if a result map indicates success.
   Looks for :status, :execution/status, :step/status, or :chain/status."
  [m]
  (= :completed (extract-status m)))

(defn ^{:stratum 1} already-done?
  "Check if a result map indicates work was already complete.
   This is a neutral outcome — not a failure."
  [m]
  (contains? already-done-statuses (extract-status m)))

(defn ^{:stratum 1} succeeded-or-done?
  "Check if a result map indicates success or already-done (neutral).
   Use this for event emission and outcome reporting."
  [m]
  (let [s (extract-status m)]
    (or (= :completed s)
        (contains? already-done-statuses s))))

(defn ^{:stratum 1} failed?
  "Check if a result map indicates failure."
  [m]
  (= :failed (extract-status m)))

(defn ^{:stratum 1} retrying?
  "Check if a result map indicates retry."
  [m]
  (= :retrying (extract-status m)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (extract-status {:status :completed})
  ;; => :completed

  (extract-status {:status :completed :result {:status :error}})
  ;; => :failed

  (already-done? {:status :already-implemented})
  ;; => true

  :leave-this-here)
