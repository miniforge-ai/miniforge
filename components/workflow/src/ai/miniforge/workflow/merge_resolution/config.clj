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
(ns ai.miniforge.workflow.merge-resolution.config
  "Tuning defaults for the merge-resolution loop (spec §10.6).
   Configuration is data, not code: the values live in
   resources/config/workflow/dag/merge-resolution-defaults.edn so they
   can be audited and overridden without touching a namespace."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private resolution-defaults-path
  "config/workflow/dag/merge-resolution-defaults.edn")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private resolution-defaults
  "Loaded once, on first use. Throws (loud) if the resource is
   missing — that would be a packaging bug, not a runtime condition."
  (delay
    (-> resolution-defaults-path
        io/resource
        slurp
        edn/read-string)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} default-budget
  "Spec §10.6 budget shape: `{:max-iterations N :stagnation-cap M}`.
   Loaded from the EDN config; see the comments there for the
   calibration rationale."
  []
  (:default-budget @resolution-defaults))

(defn ^{:stratum 2} min-stagnation-cap
  "Floor on the consecutive-recurrence count that terminates the
   loop. Misconfigured zero or negative would never terminate; the
   floor prevents that."
  []
  (:min-stagnation-cap @resolution-defaults))

(defn ^{:stratum 2} no-recurrence-count
  "The 'no recurrence yet' value for the consecutive-recurrence
   counter. Named so loop arity reads as intent rather than a stray
   `0`."
  []
  (:no-recurrence-count @resolution-defaults))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (default-budget)
  ;; => {:max-iterations 5 :stagnation-cap 2}

  :leave-this-here)
