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
(ns ai.miniforge.job-runner.in-process-work
  "Invoke a launch's claim, trusted workflow functions and outcome callback in worker order."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.refusal :as refusal]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} outcomes #{:completed :failed :cancelled})

(defn- ^{:stratum 0} claimed? [claim!]
  (try+
    (let [answer (claim!)]
      (and answer (not (anomaly/anomaly? answer))))
    (catch Object _
      (refusal/on-throw &throw-context (constantly false)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} execute!
  [{:keys [load-workflow run-workflow! run-limited-workflow! run-claimed-workflow! recover-workflow!]}
   {:launch/keys [workflow run-id inputs resources attempt recovery-attempt]}]
  (if recovery-attempt
    (get outcomes (recover-workflow! #(load-workflow workflow) run-id inputs resources recovery-attempt) :pending)
    (let [loaded (try+ (load-workflow workflow)
                       (catch Object _
                         (refusal/on-throw &throw-context (constantly nil))))]
      (if (and loaded (not (anomaly/anomaly? loaded)))
        (let [answer (cond
                       run-claimed-workflow! (if attempt
                                               (run-claimed-workflow! loaded run-id inputs resources attempt)
                                               :failed)
                       (seq resources) (run-limited-workflow! loaded run-id inputs resources)
                       :else (run-workflow! loaded run-id inputs))]
          (if (and recover-workflow! (= :pending answer)) :pending (get outcomes answer :failed)))
        :failed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-claimed!
  "Run only after the claim holds. Report a terminal outcome once, or leave
   an uncertain recovery-capable attempt for a later supervisor pass."
  [driver {:launch/keys [claim! finish! recovery-attempt] :as launch}]
  (when (claimed? claim!)
    (let [outcome (volatile! (if (or recovery-attempt (:recover-workflow! driver)) :pending :failed))]
      (try+
        (vreset! outcome (execute! driver launch))
        (catch Object _
          (refusal/on-throw &throw-context (constantly nil)))
        (finally (when (contains? outcomes @outcome) (finish! @outcome)))))))

(comment
  (run-claimed! {} {:launch/claim! (constantly false)}))
