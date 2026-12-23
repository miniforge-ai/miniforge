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
(ns ai.miniforge.job-service.pending-approvals
  "Read pending gates from the consuming application's configured authority."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} max-pending-approvals
  "Maximum gate records accepted in a single trusted approval snapshot."
  256)

(defn- ^{:stratum 0} binding-for [acting stored policy]
  (let [{scope :job-store/scope {:run/keys [id revision]} :job-store/run} stored]
    {:approval/run-id id :approval/scope scope :approval/job-revision revision
     :approval/principal-id (:acting/principal-id acting) :approval/policy-revision policy}))

(defn- ^{:stratum 0} current? [^Instant at policy candidate approval]
  (and (= policy (:policy-revision approval))
       (or (nil? (:candidate-hash approval)) (= candidate (:candidate-hash approval)))
       (.isAfter ^Instant (:expires-at approval) at)))

(defn- ^{:stratum 0} invalid []
  (refusal/refusal :fault :anomalies.job-service/invalid-approval-snapshot {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verified-view [job binding candidate at snapshot]
  (let [pending (:approval/pending snapshot)
        view (assoc job :pending-approvals pending)]
    (if (and (= #{:approval/binding :approval/pending} (set (keys snapshot)))
             (= binding (:approval/binding snapshot))
             (vector? pending)
             (<= (count pending) max-pending-approvals)
             (m/validate contract/Job view)
             (= (count pending) (count (into #{} (map :approval-id) pending)))
             (every? (partial current? at (:approval/policy-revision binding) candidate) pending))
      view
      (invalid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} view [svc acting {:keys [stored decision]} job]
  (if-let [reader (:read-pending-approvals! svc)]
    (let [policy (:decision/policy-revision decision)
          binding (binding-for acting stored policy)]
      (anomaly/let-ok [snapshot (injected/called :approval-authority reader binding)
                       at (injected/now svc)]
        (if (map? snapshot)
          (verified-view job binding (get-in job [:domain :candidate-hash]) at snapshot)
          (invalid))))
    job))

(comment
  (view {} {} {} {:pending-approvals []}))
