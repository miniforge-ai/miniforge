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
(ns ai.miniforge.job-store.history
  "Rules every adapter shares: a claim's digest check, the revision check,
   and replaying a stored history to the run it must reproduce."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} prefixes
  "Every scope `scope` is listed under: itself and each outer part of it."
  [scope]
  (map #(subvec scope 0 %) (range 1 (inc (count scope)))))

(defn ^{:stratum 0} within?
  "True when `scope` is `prefix` or begins with it."
  [prefix scope]
  (= prefix (take (count prefix) scope)))

(defn ^{:stratum 0} oldest-first
  "`runs` in the order every listing returns: oldest first by
   `:run/created-at`, ties by run id. The order comes from the runs alone,
   not from when a scope's list took each id."
  [runs]
  (vec (sort-by (juxt :run/created-at :run/id) runs)))

(defn ^{:stratum 0} not-found
  [run-id]
  (refusal/refusal :not-found :anomalies.job-store/run-not-found {:run/id run-id}))

(defn ^{:stratum 0} stale
  [run-id expected]
  (refusal/refusal :conflict :anomalies.job-store/stale-revision {:run/id run-id :job-store/expected expected}))

(defn ^{:stratum 0} claim-refusal
  "Nil when the submission `held` under a scope and key has `digest`, else the conflict."
  [held digest]
  (when (not= digest (:submission/request-digest held))
    (refusal/refusal :conflict :anomalies.job-store/idempotency-conflict
                     {:run/id (get-in held [:submission/admission :run/id])})))

(defn ^{:stratum 0} taken
  [run-id]
  (refusal/refusal :conflict :anomalies.job-store/run-id-taken {:run/id run-id}))

(defn ^{:stratum 0} broken
  [run-id detail]
  (refusal/refusal :fault :anomalies.job-store/history-broken {:run/id run-id :job-store/detail detail}))

(defn- ^{:stratum 0} admission-of
  [run]
  (select-keys run [:run/id :run/workflow :run/created-at :run/policy-revision]))

(defn- ^{:stratum 0} step
  "`run` after `event`, or the refusal that ends a replay."
  [run event]
  (let [next-run (job-run/transition run event)]
    (if (anomaly/anomaly? next-run) (reduced next-run) next-run)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unless-at
  "Nil when `run` is at `revision`, else the stale-revision conflict."
  [run revision]
  (when (not= revision (:run/revision run))
    (stale (:run/id run) revision)))

(defn ^{:stratum 1} admitted-hash
  "The history hash `run` started from: its admission's, before any event."
  [run]
  (:run/history-hash (job-run/admit (admission-of run))))

(defn ^{:stratum 1} verified
  "`{:job-store/admission a :job-store/events [e]}` when `events` replay from
   `run`'s admission through `job-run/transition` to `run` exactly, history
   hash included; else `history-broken`."
  [run events]
  (let [admission (admission-of run)
        replayed (reduce step (job-run/admit admission) events)]
    (if (= run replayed)
      {:job-store/admission admission :job-store/events (vec events)}
      (broken (:run/id run) :job-store/replay-mismatch))))
