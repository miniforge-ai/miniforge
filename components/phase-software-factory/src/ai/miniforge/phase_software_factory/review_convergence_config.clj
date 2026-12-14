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
(ns ai.miniforge.phase-software-factory.review-convergence-config
  "Validation of the review-convergence config keys
   (`:review/warning-churn-policy`, `:review/max-warning-only-cycles`).
   Their fallback values are the defaults in `review-convergence`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.review-convergence :as conv]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ReviewConvergenceConfigSchema
  "Malli schema for the convergence config keys. Open map — callers pass a
   select-keys subset before validating (see `validate-convergence-config!`)."
  [:map
   [:review/warning-churn-policy
    {:default conv/default-warning-churn-policy}
    [:enum :accept-with-warnings :needs-decomposition]]
   [:review/max-warning-only-cycles
    {:default conv/default-max-warning-only-cycles}
    [:int {:min 1}]]])

(defn- ^{:stratum 0} convergence-config-candidate
  [config]
  (merge {:review/warning-churn-policy    conv/default-warning-churn-policy
          :review/max-warning-only-cycles conv/default-max-warning-only-cycles}
         (select-keys config [:review/warning-churn-policy
                              :review/max-warning-only-cycles])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} validate-convergence-config-result
  "Validate `config`'s convergence keys. Returns config on success or a
   canonical invalid-input anomaly on failure. Merges the fallbacks UNDER
   config first, so a partial override is accepted while an invalid VALUE
   remains explicit data."
  [config]
  (let [merged (convergence-config-candidate config)]
    (if (m/validate ReviewConvergenceConfigSchema merged)
      (merge config merged)
      (anomaly/validation-anomaly
       (messages/ts :review/invalid-convergence-config)
       :review-convergence/config
       merged
       (m/explain ReviewConvergenceConfigSchema merged)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} validate-convergence-config!
  "Boundary wrapper around the canonical anomaly-returning
   `validate-convergence-config-result`. Prefer the result function; this
   wrapper preserves fail-fast startup semantics for invalid defaults.edn."
  [config]
  (let [result (validate-convergence-config-result config)]
    (when (anomaly/anomaly? result)
      (throw (IllegalArgumentException.
              (str (:anomaly/message result)
                   " "
                   (pr-str (:anomaly/data result))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A partial override is accepted; the fallbacks fill the other key
  (validate-convergence-config-result {:review/max-warning-only-cycles 3})

  ;; An invalid value comes back as an invalid-input anomaly
  (validate-convergence-config-result {:review/max-warning-only-cycles 0})

  :leave-this-here)
