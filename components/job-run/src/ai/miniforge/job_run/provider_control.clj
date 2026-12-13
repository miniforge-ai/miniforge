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
(ns ai.miniforge.job-run.provider-control
  "Keep provider control receipts bound to the immutable intent and run attempt."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-run.machine-state :as state]
   [ai.miniforge.job-run.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} handled? [control {:event/keys [dimension to control-proof]}]
  (and (= :control dimension)
       (or control-proof (and (contains? control :provider-attempt) (#{:applied :verified} to)))))

(defn- ^{:stratum 0} matches? [{:run/keys [id]} {:keys [intent provider-attempt]} proof]
  (and (some? provider-attempt)
       (= id (:proof/run-id proof))
       (= provider-attempt (:proof/attempt proof))
       (= (get-in intent [:intent/request :control-id]) (:proof/control-id proof))
       (= (hash/content-hash intent) (:proof/intent-hash proof))))

(defn- ^{:stratum 0} after-cancel [model run at]
  (let [path [:run/dimensions :execution]
        prior (:state (get-in run path))]
    (if (#{:cancelled :completed :failed} prior)
      run
      (if-let [target (when (= :running prior)
                        (state/next-state (get-in model [:machines :execution]) prior :cancelled))]
        (update-in run path state/enter target at)
        (refusal/refusal :conflict :anomalies.job-run/cannot-record-active-cancel
                         {:run/id (:run/id run) :execution/state prior})))))

(defn- ^{:stratum 0} invalid-proof [run]
  (refusal/refusal :conflict :anomalies.job-run/invalid-control-proof {:run/id (:run/id run)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} moved [model run target {:event/keys [control-id to at control-proof]}]
  (let [path [:run/controls control-id]
        control (get-in run path)]
    (if-not (matches? run control control-proof)
      (invalid-proof run)
      (anomaly/let-ok [updated (case to
                                :applied (if (= (:run/attempt run) (:provider-attempt control))
                                           (if (= :cancel (:kind control)) (after-cancel model run at) run)
                                           (invalid-proof run))
                                :verified (if (= control-proof (:control-proof control)) run (invalid-proof run)))]
        (assoc-in updated path (assoc (state/enter control target at) :control-proof control-proof))))))

(comment
  (handled? {} {}))
