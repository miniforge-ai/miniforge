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
(ns ai.miniforge.job-service.recovery
  "Retry durable admissions in a trusted supervisor's scope."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.execution :as execution]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.signed-job :as signed]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} admitted? [run]
  (= :admitted (get-in run [:run/dimensions :execution :state])))

(defn- ^{:stratum 0} running? [run]
  (= :running (get-in run [:run/dimensions :execution :state])))

(defn- ^{:stratum 0} outcome [run-id result]
  {:recovery/run-id run-id :recovery/result result})

(defn- ^{:stratum 0} authority-context [{:job-store/keys [run scope]}]
  {:recovery/run-id (:run/id run)
   :recovery/scope scope
   :recovery/workflow (:run/workflow run)
   :recovery/policy-revision (:run/policy-revision run)})

(defn- ^{:stratum 0} within? [scope stored-scope]
  (= scope (vec (take (count scope) stored-scope))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recovery-claim! [svc scope run-id attempt request authorize!]
  (or (write/require-ready svc)
      (write/commit! svc
                     #(anomaly/let-ok [stored (injected/called :store store/read-run (:store svc) run-id)]
                        (let [run (:job-store/run stored)]
                          (and (= scope (:job-store/scope stored)) (= run-id (:run/id run))
                               (= attempt (:run/attempt run)) (running? run)
                               (or (signed/refusal-for svc :reclaim nil run request)
                                   (true? (injected/called :recovery-authorizer authorize! (authority-context stored))))))))))

(defn- ^{:stratum 1} recover-one!
  [svc matches-scope? authorize! id]
  (outcome id
           (anomaly/let-ok [stored (injected/called :store store/read-run (:store svc) id)]
             (let [{:job-store/keys [run request]} stored]
               (cond
                 (not (and (= id (:run/id run)) (matches-scope? (:job-store/scope stored))))
                 (refusal/refusal :fault :anomalies.job-service/recovery-scope-mismatch {})
                 (not (admitted? run)) :already-advanced
                 (nil? request) :missing-request
                 :else
                 (anomaly/let-ok [allowed (injected/called :recovery-authorizer authorize! (authority-context stored))]
                   (if (true? allowed)
                     (or (write/require-ready svc) (execution/enqueue! svc run request))
                     :unconfirmed-authorization)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admitted!
  "Try each admission in scope once. The caller must supply a trusted recovery authorizer."
  [svc scope authorize!]
  (if (fn? authorize!)
    (anomaly/let-ok [runs (injected/called :store store/list-runs (:store svc) scope)]
      (into [] (comp (filter admitted?) (map :run/id)
                     (map (partial recover-one! svc (partial within? scope) authorize!))) runs))
    (refusal/refusal :invalid-input :anomalies.job-service/recovery-authorizer-required {})))

(defn ^{:stratum 2} admitted-run!
  "Try one candidate by ID, using its full stored scope. No scope listing is
   needed to reconfirm and enqueue an already admitted run."
  [svc scope run-id authorize!]
  (recover-one! svc (partial = scope) authorize! run-id))

(defn ^{:stratum 2} running-run!
  "Queue an exact, authorized running attempt for a recovery-capable runner."
  [svc scope run-id authorize!]
  (outcome run-id
           (anomaly/let-ok [stored (injected/called :store store/read-run (:store svc) run-id)]
             (let [{:job-store/keys [run request]} stored]
               (cond
                 (not (and (= run-id (:run/id run)) (= scope (:job-store/scope stored))))
                 (refusal/refusal :fault :anomalies.job-service/recovery-scope-mismatch {})
                 (not (running? run)) :not-running
                 (nil? request) :missing-request
                 (not (true? (injected/called :recovery-authorizer authorize! (authority-context stored))))
                 :unconfirmed-authorization
                 :else
                 (or (write/require-ready svc)
                     (execution/recover! svc run request
                                         #(recovery-claim! svc scope run-id (:run/attempt run) request authorize!))))))))

(comment
  (admitted! {} [] nil))
