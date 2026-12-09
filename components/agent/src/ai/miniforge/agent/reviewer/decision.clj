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
(ns ai.miniforge.agent.reviewer.decision
  "The severity order of review decisions, and the strongest decision among
   several reviews."
  (:require
   [ai.miniforge.agent.reviewer.issues :as issues]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private review-decision-rank
  {:approved 0
   :conditionally-approved 1
   :changes-requested 2
   :rejected 3})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} strongest-review-decision
  [reviews]
  (->> reviews
       (map #(issues/normalize-llm-decision (:review/decision %)))
       (apply max-key #(get review-decision-rank % 0))))
