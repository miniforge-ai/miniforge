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
(ns ai.miniforge.job-service.outcome
  "Persist an execution event, fencing final outcomes to the worker's claimed attempt."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.signed-job :as signed]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} outcome-write-attempts
  "Bound the optimistic retry when unrelated writers are advancing the revision."
  3)

(defn ^{:stratum 0} append! [svc run-id revision target]
  (anomaly/let-ok [at (injected/now svc)]
    (injected/called :store store/append-event! (:store svc) run-id revision
                     {:event/dimension :execution :event/to target :event/at at})))

(defn- ^{:stratum 0} active-attempt? [run attempt]
  (and (= attempt (:run/attempt run))
       (= :running (get-in run [:run/dimensions :execution :state]))))

(defn- ^{:stratum 0} control-history-revision [svc run-id revision failure]
  (anomaly/let-ok [{:job-store/keys [events]} (injected/called :store store/run-history (:store svc) run-id)]
    (if (and (< revision (count events))
             (every? #(= :control (:event/dimension %)) (subvec events revision)))
      (count events)
      failure)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} claim!
  "Refresh a launch revision across control-only changes. The new append
   still requires the store's exact revision and a valid execution transition."
  [svc {:run/keys [id] :as run} request]
  (loop [revision (:run/revision run) remaining outcome-write-attempts]
    (let [answer (or (write/require-ready svc) (write/commit! svc #(or (signed/refusal-for svc :claim nil run request)
                                                                       (append! svc id revision :running))))]
      (if (and (> remaining 1) (= :anomalies.job-store/stale-revision (anomaly/subtype answer)))
        (let [fresh (control-history-revision svc id revision answer)]
          (if (integer? fresh) (recur fresh (dec remaining)) fresh))
        answer))))

(defn ^{:stratum 1} record!
  "Record a terminal outcome only while this execution attempt is still running."
  [svc run-id attempt target]
  (loop [remaining outcome-write-attempts]
    (let [answer (anomaly/let-ok [stored (injected/called :store store/read-run (:store svc) run-id)]
                   (let [run (:job-store/run stored)]
                     (when (active-attempt? run attempt)
                       (append! svc run-id (:run/revision run) target))))]
      (if (and (> remaining 1) (= :anomalies.job-store/stale-revision (anomaly/subtype answer)))
        (recur (dec remaining))
        answer))))

(comment
  (active-attempt? {:run/attempt 1 :run/dimensions {:execution {:state :running}}} 1))
