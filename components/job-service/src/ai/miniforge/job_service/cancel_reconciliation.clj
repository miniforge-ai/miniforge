;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.cancel-reconciliation
  "Reconcile a trusted control whose effect requires no worker or environment."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} matching? [stored scope run-id control-id]
  (let [{:job-store/keys [run] saved-scope :job-store/scope} stored
        cancellation (get-in run [:run/controls control-id])]
    (and (= scope saved-scope)
         (= run-id (:run/id run))
         (= :cancel (:kind cancellation))
         (= (first saved-scope) (str (get-in cancellation [:intent :intent/tenant-id]))))))

(defn- ^{:stratum 0} still-current [decision request policy-revision run]
  (when-not (and (= policy-revision (:decision/policy-revision decision))
                 (= (:run/revision run) (inc (get-in request [:expected :job-revision]))))
    (refusal/error :conflict :anomalies.job-service/stale-control :stale {})))

(defn- ^{:stratum 0} applied-in-history? [history control-id]
  (boolean
   (some #(and (= control-id (:event/control-id %)) (:event/cancel-before-start? %))
         (:job-store/events history))))

(defn- ^{:stratum 0} record! [svc run-id revision {:event/keys [control-id] :as event}]
  (anomaly/let-ok [_ (write/require-store-ready svc)
                   saved (control/write-refusal
                          (write/commit! svc #(injected/called :store store/append-event! (:store svc)
                                                               run-id revision event)))]
    (control/status (:job-store/run saved) control-id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} apply! [svc stored control-id {:intent/keys [tenant-id principal-id policy-revision request]}]
  (let [{:job-store/keys [run]} stored
        {:run/keys [id revision]} run]
    (anomaly/let-ok [at (injected/now svc)
                     acting {:acting/tenant-id tenant-id :acting/principal-id principal-id
                             :acting/established-at (str at)}
                     decision (access/allowed svc acting :run/control (access/run-in stored))
                     _ (still-current decision request policy-revision run)
                     _ (control/confirm-target svc acting run request)]
      (record! svc id revision {:event/dimension :control :event/to :applied :event/at at
                                :event/control-id control-id :event/cancel-before-start? true}))))

(defn- ^{:stratum 1} verify! [svc {:run/keys [id revision]} control-id]
  (anomaly/let-ok [history (control/write-refusal (injected/called :store store/run-history (:store svc) id))]
    (if (applied-in-history? history control-id)
      (anomaly/let-ok [at (injected/now svc)]
        (record! svc id revision {:event/dimension :control :event/to :verified :event/at at
                                  :event/control-id control-id}))
      (refusal/error :conflict :anomalies.job-service/stale-control :stale {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance! [svc scope run-id control-id]
  (anomaly/let-ok [stored (control/supervisor-run svc run-id)]
    (if (matching? stored scope run-id control-id)
      (let [run (:job-store/run stored)
            {:keys [state intent]} (get-in run [:run/controls control-id])]
        (case state
          :queued (or (write/require-store-ready svc) (apply! svc stored control-id intent))
          :applied (or (write/require-store-ready svc) (verify! svc run control-id))
          (control/status run control-id)))
      (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {}))))

(comment
  (advance! {} [] (random-uuid) (random-uuid)))
