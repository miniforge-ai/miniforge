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
(ns ai.miniforge.job-service.service
  "The service's operations. Each authenticates its request and asks the
   Authorizer before it reads a run into its answer or writes one."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service.ceiling :as ceiling]
   [ai.miniforge.job-service.execution :as execution]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.signed-job :as signed]
   [ai.miniforge.job-service.inputs :as inputs]
   [ai.miniforge.job-service.paging :as paging]
   [ai.miniforge.job-service.pending-approvals :as approvals]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as job-store])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} system-now [] (Instant/now))

(defn ^{:stratum 0} describe
  [svc material]
  (anomaly/let-ok [_ (access/acting svc material)]
    contract/service-descriptor))

(defn ^{:stratum 0} schema
  [svc material schema-name]
  (anomaly/let-ok [_ (access/acting svc material)]
    (let [document (contract/schema-document schema-name)]
      (if (anomaly/anomaly? document)
        (refusal/error :not-found :anomalies.job-service/unknown-schema :not-found {:schema schema-name})
        document))))

(defn ^{:stratum 0} requested
  "The SubmitRequest `body` holds; else `unsupported` for an api_version
   this service does not accept, or `invalid-request`."
  [body]
  (let [request (contract/read-submit body)
        data (:anomaly/data request)]
    (cond
      (not (anomaly/anomaly? request)) request
      (= :unsupported (:anomaly/type request))
      (refusal/error :unsupported :anomalies.job-service/unsupported-version :unsupported data)
      :else (refusal/error :invalid-input :anomalies.job-service/invalid-request :invalid-request data))))

(defn ^{:stratum 0} submittable
  "The Authorizer's decision to let `acting` submit a run of `workflow`,
   when the catalog publishes it. The Authorizer is asked first, and a
   refusal answers the same `unknown-workflow` an unpublished workflow
   gets, carrying only the workflow asked for, so no caller learns that a
   workflow it may not run exists. An Authorizer fault passes through."
  [svc acting workflow]
  (let [decision (access/allowed svc acting :run/submit (access/own-run acting workflow))
        unknown (refusal/error :invalid-input :anomalies.job-service/unknown-workflow :invalid-request
                               {:workflow workflow})]
    (cond
      (= :anomalies.job-service/forbidden (anomaly/subtype decision)) unknown
      (anomaly/anomaly? decision) decision
      (some #(= workflow (select-keys % [:id :version])) (:workflows svc)) decision
      :else unknown)))

(defn ^{:stratum 0} submission
  [svc acting decision idempotency-key request]
  (anomaly/let-ok [run-id (injected/run-id svc)
                   at (injected/now svc)]
    (let [digest (contract/request-hash :submit request)
          admission {:run/id run-id
                     :run/workflow (:workflow request)
                     :run/created-at at
                     :run/policy-revision (:decision/policy-revision decision)}]
      {:submission/scope (access/scope acting)
       :submission/idempotency-key idempotency-key
       :submission/request-digest digest
       :submission/request request
       :submission/admission admission})))

(defn ^{:stratum 0} receipt
  "The answer to a submit that created or replayed `run`. A replay answers
   the run as it is now, so it needs the Authorizer's leave to read the
   run; without it, the answer holds only the run id."
  [svc acting {:job-store/keys [run created?]}]
  (let [may-read (when-not created?
                   (access/permitted svc acting :run/read (access/own-run acting (:run/workflow run))))
        id-only {:job-service/run-id (:run/id run) :job-service/created? false}]
    (cond
      (= :anomalies.job-service/forbidden (anomaly/subtype may-read)) id-only
      (anomaly/anomaly? may-read) may-read
      :else (anomaly/let-ok [job (job-run/job run)] {:job-service/job job :job-service/created? created?}))))

(defn ^{:stratum 0} created
  "The store's answer to a create, with the refusals a caller acts on as
   contract errors: a key reused for another request, a key the store does
   not take, and a store that does not take the write."
  [result]
  (case (anomaly/subtype result)
    :anomalies.job-store/idempotency-conflict
    (refusal/error :conflict :anomalies.job-service/key-conflict :key-conflict {})
    :anomalies.job-store/invalid-input
    (refusal/error :invalid-input :anomalies.job-service/invalid-request :invalid-request (:anomaly/data result))
    :anomalies.job-store/store-unavailable
    (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {})
    result))

(defn- ^{:stratum 0} existing-resource-request
  [svc acting idempotency-key request]
  (let [digest (contract/request-hash :submit request)]
    (or (injected/called :store job-store/admitted-run (:store svc) (access/scope acting) idempotency-key digest)
        (refusal/error :unsupported :anomalies.job-service/unsupported-resource-limits :unsupported {}))))

(defn ^{:stratum 0} authorized
  "Return the stored run and its authorization decision for the action.
   Unknown and inaccessible runs both answer the same not-found."
  [svc stored acting run-id action]
  (let [unseen (refusal/error :not-found :anomalies.job-service/not-found :not-found {:run/id run-id})
        in-tenant? (and (not (anomaly/anomaly? stored))
                        (= (str (:acting/tenant-id acting)) (first (:job-store/scope stored))))
        decision (when in-tenant? (access/allowed svc acting action (access/run-in stored)))]
    (cond
      (= :anomalies.job-store/run-not-found (anomaly/subtype stored)) unseen
      (= :anomalies.job-store/invalid-input (anomaly/subtype stored))
      (refusal/error :invalid-input :anomalies.job-service/invalid-request :invalid-request (:anomaly/data stored))
      (anomaly/anomaly? stored) stored
      (not in-tenant?) unseen
      (= :anomalies.job-service/forbidden (anomaly/subtype decision)) unseen
      (anomaly/anomaly? decision) decision
      :else {:stored stored :decision decision})))

(defn ^{:stratum 0} usable
  "`found` with `descriptor` when the Authorizer lets `acting` submit a run
   of it; else `found` when it does not; else its fault, ending the reduce."
  [svc acting found descriptor]
  (let [decision (access/permitted svc acting :run/submit (access/own-run acting descriptor))]
    (cond
      (= :anomalies.job-service/forbidden (anomaly/subtype decision)) found
      (anomaly/anomaly? decision) (reduced decision)
      :else (conj found descriptor))))

(defn ^{:stratum 0} readiness [svc]
  {:readiness/write? (write/ready? svc)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured
  "`ports` with the system clock, random run ids, a refusal log that keeps
   nothing, and the shipped ceilings and paging for any it leaves out;
   else a shipped config's load fault."
  [ports]
  (anomaly/let-ok [ceilings (get ports :ceilings ceiling/shipped)
                   paging (get ports :paging paging/shipped)]
    (merge {:now system-now :run-id random-uuid :refusal-log (constantly nil) :execution-log (constantly nil)
            :ceilings ceilings :paging paging}
           ports)))

(defn ^{:stratum 1} submit!
  [svc material idempotency-key body]
  (anomaly/let-ok [acting (access/acting svc material)
                   request (requested body)
                   decision (submittable svc acting (:workflow request))
                   _ (inputs/validate-request svc request)
                   _ (ceiling/above (:ceilings svc) (:resources request))
                   admitted (created
                             (if (and (seq (:resources request)) (not (runner/resource-limits? (:runner svc))))
                               (existing-resource-request svc acting idempotency-key request)
                               (anomaly/let-ok [_ (write/require-ready svc)
                                                pending (submission svc acting decision idempotency-key request)]
                                 (write/commit! svc #(signed/reserve! svc acting pending)))))
                   _ (when-not (true? (:job-store/created? admitted))
                       (signed/refusal-for svc :replay acting (:job-store/run admitted) request))]
    (when (true? (:job-store/created? admitted))
      (execution/enqueue! svc (:job-store/run admitted) request))
    (receipt svc acting admitted)))

(defn ^{:stratum 1} readable
  "The stored run when the caller may read it."
  [svc acting run-id]
  (anomaly/let-ok [answer (authorized svc (injected/called :store job-store/read-run (:store svc) run-id)
                                      acting run-id :run/read)]
    (:stored answer)))

(defn ^{:stratum 1} workflows
  [svc material]
  (anomaly/let-ok [acting (access/acting svc material)]
    (reduce (partial usable svc acting) [] (:workflows svc))))

(defn ^{:stratum 1} inspect
  [svc material run-id]
  (anomaly/let-ok [acting (access/acting svc material)
                   result (authorized svc (injected/called :store job-store/read-run (:store svc) run-id)
                                      acting run-id :run/read)
                   job (job-run/job (get-in result [:stored :job-store/run]))]
    (approvals/view svc acting result job)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} events
  [svc material run-id cursor-text]
  (anomaly/let-ok [acting (access/acting svc material)
                   _ (readable svc acting run-id)
                   cursor (paging/read-cursor cursor-text)
                   history (injected/called :store job-store/run-history (:store svc) run-id)]
    (paging/page (:paging svc) history cursor)))

(comment
  (requested "{\"api_version\":\"2.0\"}")
  (submittable {:authorizer nil :workflows []} {} {:id "deploy" :version "1.0.0"}))
