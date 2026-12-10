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
(ns ai.miniforge.agent-environment.lifecycle.judge
  "The readiness judge for one leased environment: its state and declared
   checks, read and run through the provider, classified with the
   requester's command exit code."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import
   [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observed-for
  "`state` when it reads the leased environment, else `uid-mismatch`."
  [lease state]
  (if (or (anomaly/anomaly? state) (= (:lease/environment-uid lease) (:observed/environment-uid state)))
    state
    (refusal/reason-anomaly :anomalies.agent-environment/uid-mismatch
                            {:observed/environment-uid (:observed/environment-uid state)})))

(defn- ^{:stratum 0} verdict-call
  "A verdict as the call's value, its reason on the receipt; an anomaly as is."
  [verdict]
  (if (anomaly/anomaly? verdict) verdict {:call/value verdict :call/steps [] :call/reason (:readiness/reason verdict)}))

(defn- ^{:stratum 0} with-result
  "`results` with `check`'s, run for its timeout or what is left before
   `deadline`; none from the deadline on. A provider anomaly ends the snapshot."
  [c target deadline results check]
  (let [left (- deadline (inst-ms (support/now c)))
        result (when (pos? left)
                 (protocol/run-check! (support/provider c) target check
                                      (min left (.toMillis (Duration/ofSeconds (:check/timeout-seconds check))))))]
    (cond
      (not (pos? left)) (reduced results)
      (anomaly/anomaly? result) (reduced result)
      :else (conj results result))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} snapshot
  "One verdict, or the anomaly that stopped it. State is read first, so no
   check runs once the provider reports another environment."
  [c lease target declaration exit-code deadline]
  (anomaly/let-ok [state (observed-for lease (protocol/observe-state (support/provider c) target))
                   results (reduce (partial with-result c target deadline) [] (:declaration/checks declaration))]
    (readiness/classify declaration {:evidence/observed state
                                     :evidence/results results
                                     :evidence/command-exit-code exit-code})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} judged
  "The call for `leased`: the verdict, or the anomaly that stopped it. Its
   checks end at the declaration's timeout, capped by the controller's."
  [c _acting lease target declaration exit-code]
  (let [cap (get-in c [:controller/judge :judge/max-timeout-seconds])
        seconds (min (:declaration/timeout-seconds declaration) cap)
        deadline (+ (inst-ms (support/now c)) (.toMillis (Duration/ofSeconds seconds)))]
    (verdict-call (snapshot c lease target declaration exit-code deadline))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (.toMillis (Duration/ofSeconds 15))
  :rcf)
