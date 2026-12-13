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
(ns ai.miniforge.job-service.provider-control-authority
  "Confirm the queued intent before asking the trusted provider for an effect."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} only-queued-since? [svc {:run/keys [id revision]} queued-revision]
  (if (= queued-revision revision)
    true
    (anomaly/let-ok [{:job-store/keys [events]}
                     (control/write-refusal (injected/called :store store/run-history (:store svc) id))]
      (and (< queued-revision revision)
           (= revision (count events))
           (every? #(= [:control :queued] ((juxt :event/dimension :event/to) %))
                   (subvec events queued-revision))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} still-current [svc run request provider-attempt]
  (anomaly/let-ok [queued-only? (only-queued-since? svc run (inc (get-in request [:expected :job-revision])))]
    (when-not (and queued-only? (= provider-attempt (:run/attempt run)))
      (refusal/error :conflict :anomalies.job-service/stale-control :stale {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} apply-effect! [svc {:job-store/keys [run] :as stored} binding at]
  (let [{:control/keys [attempt intent]} binding
        {:intent/keys [principal-id tenant-id policy-revision request]} intent
        acting {:acting/tenant-id tenant-id :acting/principal-id principal-id :acting/established-at (str at)}]
    (anomaly/let-ok [_ (still-current svc run request attempt)
                     decision (access/allowed svc acting (contract/control-action (:kind request)) (access/run-in stored))
                     _ (when-not (= policy-revision (:decision/policy-revision decision))
                         (refusal/error :conflict :anomalies.job-service/stale-control :stale {}))
                     _ (control/confirm-target svc acting run request)
                     _ (write/require-ready svc)]
      (write/commit! svc #(injected/called :provider-control (:apply-provider-control! svc)
                                           (assoc binding :control/observed-job-revision (:run/revision run)))))))

(comment
  (apply-effect! {} {} {} nil))
