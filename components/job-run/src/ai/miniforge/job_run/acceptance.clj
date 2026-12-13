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
(ns ai.miniforge.job-run.acceptance
  "Checks private receipt bindings for an authority-backed acceptance control."
  (:require [ai.miniforge.job-run.machine-state :as state]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bound-decision? [{:keys [kind acceptance-protocol]}]
  (and (= :acceptance-decision kind) (= :receipt-v1 acceptance-protocol)))

(defn ^{:stratum 0} matches?
  [{:run/keys [id candidate-hash]} {:keys [intent decision]} proof]
  (let [{:intent/keys [request policy-revision]} intent]
    (and (= id (:proof/run-id proof))
         (= (:control-id request) (:proof/control-id proof))
         (= decision (:proof/decision proof))
         (= candidate-hash (get-in request [:expected :candidate-hash]) (:proof/candidate-hash proof))
         (= policy-revision (get-in request [:expected :policy-revision]) (:proof/policy-revision proof)))))

(defn ^{:stratum 0} target [decision]
  ({:approve :accepted :reject :rejected} decision))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} direct-decision? [run dimension to]
  (and (= :domain dimension)
       (#{:accepted :rejected} to)
       (= :validated (get-in run [:run/dimensions :domain :state]))
       (some bound-decision? (vals (:run/controls run)))))

(defn ^{:stratum 1} applied
  [model run control-state {:event/keys [control-id at acceptance-proof]}]
  (let [domain-path [:run/dimensions :domain]
        control-path [:run/controls control-id]
        domain (get-in run domain-path)
        control (get-in run control-path)
        target-state (when (= :validated (:state domain))
                       (state/next-state (get-in model [:machines :domain]) :validated (target (:decision control))))]
    (when (and target-state (matches? run control acceptance-proof))
      (-> run
          (update-in domain-path state/enter target-state at)
          (assoc-in control-path (assoc (state/enter control control-state at) :acceptance-proof acceptance-proof))))))

(comment
  (bound-decision? {:kind :cancel}))
