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
(ns ai.miniforge.job-service.control
  "Authorizes and records control intent before any reconciliation."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.provider-control-kinds :as provider-kinds]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.service :as service]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} requested [body]
  (let [request (contract/read-control body)]
    (case (:anomaly/type request)
      :unsupported (refusal/error :unsupported :anomalies.job-service/unsupported-version :unsupported {})
      :invalid-input (refusal/error :invalid-input :anomalies.job-service/invalid-request :invalid-request {})
      request)))

(defn- ^{:stratum 0} intention [{:acting/keys [tenant-id principal-id]} policy-revision request]
  {:intent/tenant-id tenant-id :intent/principal-id principal-id
   :intent/policy-revision policy-revision :intent/request request})

(defn ^{:stratum 0} status [run control-id]
  (anomaly/let-ok [job (job-run/job run)]
    (or (some #(when (= control-id (:control-id %)) %) (:controls job))
        (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {}))))

(defn ^{:stratum 0} write-refusal [result]
  (case (anomaly/subtype result)
    (:anomalies.job-store/stale-revision :anomalies.job-run/stale-control-intent)
    (refusal/error :conflict :anomalies.job-service/stale-control :stale {})
    :anomalies.job-store/store-unavailable
    (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {})
    result))

(defn ^{:stratum 0} confirm-target [svc acting run request]
  (if-let [confirm! (:confirm-control-target! svc)]
    (anomaly/let-ok [confirmed (injected/called :control-target confirm! acting (job-run/job run) request)]
      (when-not (true? confirmed)
        (refusal/error :conflict :anomalies.job-service/stale-control :stale {})))
    (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {})))

(defn- ^{:stratum 0} queued-event [svc run intent at]
  (let [{:keys [control-id kind payload]} (:intent/request intent)]
    (cond-> {:event/dimension :control :event/to :queued :event/at at
             :event/control-id control-id :event/kind kind :event/control-intent intent}
      (:decision payload) (assoc :event/decision (:decision payload))
      (= :acceptance-decision kind) (assoc :event/acceptance-protocol :receipt-v1)
      (and (contains? (provider-kinds/configured svc) kind)
           (or (= :approval-decision kind)
               (and (#{:input :cancel} kind)
                    (= :running (get-in run [:run/dimensions :execution :state])))))
      (assoc :event/provider-control? true))))

(defn- ^{:stratum 0} require-input-attempt [svc run kind]
  (when (and (= :input kind) (contains? (provider-kinds/configured svc) kind)
             (not= :running (get-in run [:run/dimensions :execution :state])))
    (refusal/error :conflict :anomalies.job-service/stale-control :stale {})))

(defn- ^{:stratum 0} replay-stale [answer control-id reauthorize! replay!]
  (if (= :anomalies.job-service/stale-control (anomaly/subtype answer))
    (anomaly/let-ok [{:keys [stored decision]} (reauthorize!)]
      (let [run (:job-store/run stored)]
        (if-let [winner (get-in run [:run/controls control-id])]
          (replay! run (:intent winner) (:decision/policy-revision decision))
          answer)))
    answer))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} supervisor-run [svc run-id]
  (let [answer (injected/called :store store/read-run (:store svc) run-id)]
    (if (= :anomalies.job-store/run-not-found (anomaly/subtype answer))
      (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {})
      (write-refusal answer))))

(defn- ^{:stratum 1} authorize-request [svc acting run-id request]
  (service/authorized svc (write-refusal (injected/called :store store/read-run (:store svc) run-id))
                      acting run-id (contract/control-action (:kind request))))

(defn- ^{:stratum 1} replay [run control-id saved intent]
  (if (and saved
           (= (dissoc saved :intent/request) (dissoc intent :intent/request))
           (= (contract/request-hash :control (:intent/request saved))
              (contract/request-hash :control (:intent/request intent))))
    (status run control-id)
    (refusal/error :conflict :anomalies.job-service/control-id-conflict :key-conflict {})))

(defn ^{:stratum 1} inspect [svc material run-id control-id]
  (anomaly/let-ok [acting (access/acting svc material)
                   stored (service/readable svc acting run-id)]
    (status (:job-store/run stored) control-id)))

(defn- ^{:stratum 1} record! [svc acting run intent]
  (let [{:keys [control-id expected kind] :as request} (:intent/request intent)
        ready! (if (and (= :cancel kind) (= :admitted (get-in run [:run/dimensions :execution :state])))
                 write/require-store-ready write/require-ready)]
    (anomaly/let-ok [_ (ready! svc)
                     _ (require-input-attempt svc run kind)
                     at (injected/now svc)
                     queued (queued-event svc run intent at)
                     _ (write-refusal (job-run/transition run queued))
                     _ (confirm-target svc acting run request)
                     _ (ready! svc)
                     saved (write-refusal
                            (write/commit! svc #(injected/called :store store/append-event! (:store svc)
                                                                 (:run/id run) (:job-revision expected) queued)))]
      (status (:job-store/run saved) control-id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} queue! [svc material run-id body]
  (anomaly/let-ok [acting (access/acting svc material)
                   request (requested body)
                   authorized (authorize-request svc acting run-id request)]
    (let [run (get-in authorized [:stored :job-store/run])
          policy-revision (get-in authorized [:decision :decision/policy-revision])
          control-id (:control-id request)
          existing (get-in run [:run/controls control-id])
          intent (intention acting policy-revision request)]
      (if existing
        (replay run control-id (:intent existing) intent)
        (replay-stale (record! svc acting run intent) control-id
                      #(authorize-request svc acting run-id request)
                      (fn [fresh saved current-policy]
                        (replay fresh control-id saved (intention acting current-policy request))))))))

(comment
  (queue! {} {} (random-uuid) "{}"))
