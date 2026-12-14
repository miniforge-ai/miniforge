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
(ns ai.miniforge.job-service-http.dispatch
  "Translate known v1 operations and their service results to Ring responses."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service-http.request :as request]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service.interface :as service]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} encode [status schema result]
  (anomaly/let-ok [value result]
    (response/record status schema value)))

(defn- ^{:stratum 0} ready [svc]
  (if (:readiness/write? (service/readiness svc))
    {:status response/no-content :headers response/uncached}
    (response/error :not-write-ready)))

(defn- ^{:stratum 0} submitted [answer]
  (if (= :anomalies.job-service/unsupported-resource-limits (anomaly/subtype answer))
    (response/error :unsupported :error/resource-limits-unsupported (:unsupported response/statuses))
    (anomaly/let-ok [answer answer]
      (let [{:job-service/keys [job run-id created?]} answer
            status (if created? response/created response/ok)]
        (if job
          (response/record status contract/Job job)
          (response/record status contract/JobRef {:run-id run-id}))))))

(defn- ^{:stratum 0} queue-control [svc material path-id view]
  (let [run-id (parse-uuid path-id)
        text (request/utf8 (:http/body view))]
    (if (and run-id text)
      (anomaly/let-ok [control (service/queue-control! svc material run-id text)]
        (response/record (if (= :queued (:state control)) response/accepted response/ok)
                         contract/ControlStatus control))
      (response/error :invalid-request))))

(defn- ^{:stratum 0} artifact-content [svc material run-id path-id]
  (if-let [id (parse-uuid path-id)]
    (let [answer (service/artifact-content svc material run-id id)]
      (if (= :anomalies.job-service/artifact-content-unavailable (anomaly/subtype answer))
        (response/error :unsupported :error/artifact-download-unavailable (:unsupported response/statuses))
        (anomaly/let-ok [bytes answer] (response/attachment bytes))))
    (response/error :invalid-request)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit [svc material view]
  (if-let [text (request/utf8 (:http/body view))]
    (submitted (service/submit! svc material (get-in view [:http/headers "idempotency-key"]) text))
    (response/error :invalid-request)))

(defn- ^{:stratum 1} job-read [svc material op params query]
  (if-let [run-id (parse-uuid (:run-id params))]
    (case op
      :inspect (encode response/ok contract/Job (service/inspect svc material run-id))
      :events (encode response/ok contract/EventsPage (service/events svc material run-id (get query "cursor")))
      :inspect-control (if-let [id (parse-uuid (:control-id params))]
                         (encode response/ok contract/ControlStatus (service/inspect-control svc material run-id id))
                         (response/error :invalid-request))
      :artifacts (encode response/ok contract/Artifacts (service/artifacts svc material run-id))
      :artifact (if-let [id (parse-uuid (:artifact-id params))]
                  (encode response/ok contract/ArtifactRef (service/artifact svc material run-id id))
                  (response/error :invalid-request))
      :artifact-content (artifact-content svc material run-id (:artifact-id params))
      :receipts (encode response/ok contract/Receipts (service/receipts svc material run-id)))
    (response/error :invalid-request)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} respond [svc {:keys [op params]} material view query]
  (let [answer (case op
                 :live {:status response/no-content :headers response/uncached}
                 :ready (ready svc)
                 :describe (encode response/ok contract/ServiceDescriptor (service/describe svc material))
                 :schema (anomaly/let-ok [schema-text (service/schema svc material (:name params))]
                           (response/body response/ok response/json schema-text))
                 :workflows (anomaly/let-ok [items (service/workflows svc material)]
                              (response/record response/ok contract/Workflows {:workflows items}))
                 :submit (submit svc material view)
                 :queue-control (queue-control svc material (:run-id params) view)
                 (:inspect :events :inspect-control :artifacts :artifact :artifact-content :receipts)
                 (job-read svc material op params query))]
    (if (anomaly/anomaly? answer)
      (response/error (response/code answer))
      answer)))

(comment
  (respond {} {:op :live} nil nil nil))
