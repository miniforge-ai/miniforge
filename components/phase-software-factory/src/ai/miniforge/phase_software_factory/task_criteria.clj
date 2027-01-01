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
(ns ai.miniforge.phase-software-factory.task-criteria
  "The acceptance criteria a phase gives its agent.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} from-input
  "The acceptance criteria in INPUT, a run's input: a DAG task's own, else
   the spec's. They are passed as given; the agents' prompts clean them. Nil
   when there are none, or when a hand-written plan gives a scalar."
  [input]
  (let [criteria (get input :task/acceptance-criteria (:acceptance-criteria input))]
    (when (or (string? criteria) (coll? criteria))
      (not-empty criteria))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} spec-criteria?
  "True when INPUT's acceptance criteria are its spec's, not a DAG task's
   own: the review of the spec's whole change cites evidence for each."
  [input]
  (and (not (contains? input :task/acceptance-criteria))
       (some? (from-input input))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (from-input {:acceptance-criteria ["The gate passes"]})
  (spec-criteria? {:acceptance-criteria ["The gate passes"]})
  :leave-this-here)
