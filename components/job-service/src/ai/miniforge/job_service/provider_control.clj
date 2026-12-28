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
(ns ai.miniforge.job-service.provider-control
  "Reconcile application-backed control effects from trusted receipts."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.provider-control-authority :as authority]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} binding-for [{:job-store/keys [scope run]} {:keys [intent provider-attempt]}]
  {:control/scope scope :control/run-id (:run/id run) :control/attempt provider-attempt
   :control/intent intent :control/intent-hash (hash/content-hash intent)})

(defn- ^{:stratum 0} owned? [{:job-store/keys [scope run]} expected-scope run-id entry]
  (and (= scope expected-scope)
       (= run-id (:run/id run))
       (contains? entry :provider-attempt)
       (= (first scope) (str (get-in entry [:intent :intent/tenant-id])))))

(defn- ^{:stratum 0} record! [svc {:run/keys [id revision] :as run} control-id at target proof]
  (let [event (cond-> {:event/dimension :control :event/to target :event/at at :event/control-id control-id}
                proof (assoc :event/control-proof proof))]
    (anomaly/let-ok [_ (job-run/transition run event)
                     _ (write/require-ready svc)
                     saved (control/write-refusal
                            (write/commit! svc #(injected/called :store store/append-event! (:store svc)
                                                                 id revision event)))]
      (control/status (:job-store/run saved) control-id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reconcile! [svc {:job-store/keys [run] :as stored} control-id {:keys [state kind control-proof] :as entry}]
  (let [binding (binding-for stored entry)]
    (anomaly/let-ok [_ (write/require-ready svc)
                     at (injected/now svc)]
      (let [read (write/commit! svc #(injected/called :control-proof (:read-control-proof! svc) binding))
            absent? (and (= :cancel kind) (= :anomalies.job-control/not-dispatched (anomaly/subtype read)))
            refused? (and (= :queued state) absent? (#{:completed :failed :cancelled} (get-in run [:run/dimensions :execution :state])))]
        (anomaly/let-ok [proof (if absent? nil read)
                         answer (if (and (= :queued state) (nil? proof) (not refused?))
                                  (authority/apply-effect! svc stored binding at)
                                  proof)]
          (cond
            refused? (record! svc run control-id at :refused nil)
            (and (= :queued state) (some? answer)) (record! svc run control-id at :applied answer)
            (and (= :applied state) answer (= control-proof answer)) (record! svc run control-id at :verified answer)
            :else (control/status run control-id)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance! [svc scope run-id control-id]
  (anomaly/let-ok [stored (control/supervisor-run svc run-id)]
    (let [run (:job-store/run stored)
          entry (get-in run [:run/controls control-id])]
      (cond
        (not (owned? stored scope run-id entry))
        (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {})
        (and (#{:queued :applied} (:state entry)) (:read-control-proof! svc) (:apply-provider-control! svc))
        (reconcile! svc stored control-id entry)
        :else (control/status run control-id)))))

(comment
  (advance! {} [] (random-uuid) (random-uuid)))
