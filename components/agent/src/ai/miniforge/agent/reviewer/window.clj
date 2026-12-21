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
(ns ai.miniforge.agent.reviewer.window
  "Context-window fit for a reviewer system prompt and user prompt: whether
   they fit the effective window, and the longest text prefix that does."
  (:require
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} estimated-input-tokens
  [system user-prompt]
  (:estimated-input-tokens (llm/prompt-size-telemetry system user-prompt)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fits-effective-window?
  [system user-prompt effective-window]
  (or (nil? effective-window)
      (< (estimated-input-tokens system user-prompt) effective-window)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} max-fitting-prefix-length
  [base-system text user-prompt effective-window]
  (loop [lo 1
         hi (count text)
         best 0]
    (if (> lo hi)
      best
      (let [mid (quot (+ lo hi) 2)
            prefix (subs text 0 mid)]
        (if (fits-effective-window? (str base-system prefix) user-prompt effective-window)
          (recur (inc mid) hi mid)
          (recur lo (dec mid) best))))))
