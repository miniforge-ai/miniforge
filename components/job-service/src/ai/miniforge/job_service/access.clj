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
(ns ai.miniforge.job-service.access
  "Who is asking and what they may do: the acting context a request
   authenticates to, the run an action is on, and the Authorizer's
   decision."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.tenancy.interface :as tenancy]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused
  "The anomaly types an Authenticator answers when it does not accept the
   material it was shown. Any other anomaly is a fault on its side."
  #{:unauthorized :invalid-input})

(defn ^{:stratum 0} scope
  "The job store scope of the runs `acting` submits: its tenant, then its
   principal. Both come from the authenticated answer, never the request,
   and an idempotency key is unique within this scope."
  [{:acting/keys [tenant-id principal-id]}]
  [(str tenant-id) (str principal-id)])

(defn ^{:stratum 0} workflow-ref
  "caller-identity's form of the job-contract WorkflowRef or descriptor
   `workflow`."
  [{:keys [id version]}]
  {:workflow/id id :workflow/version version})

(defn- ^{:stratum 0} asked
  [{:keys [authorizer]} acting action resource]
  (caller-identity/authorize authorizer acting action resource))

(defn- ^{:stratum 0} verdict
  "`decision` when it allows; else `forbidden`, which carries nothing; else
   the Authorizer's fault."
  [decision]
  (if (or (anomaly/anomaly? decision) (:decision/allowed? decision))
    decision
    (refusal/error :unauthorized :anomalies.job-service/forbidden :forbidden {})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permitted
  "The Authorizer's decision when it lets `acting` take `action` on
   `resource`; else `forbidden`, which carries nothing; else its fault.
   Logs nothing: for a check the caller did not ask for, such as
   discovery's filter."
  [svc acting action resource]
  (verdict (asked svc acting action resource)))

(defn ^{:stratum 1} allowed
  "As `permitted`, for an action the caller asked for. A refusal's reason
   stays on the server: the `:refusal-log` port is called with the action,
   `acting`, `resource` and the decision. The log's answer, or an
   exception it throws, changes nothing; an Error propagates, as from
   every port."
  [{:keys [refusal-log] :as svc} acting action resource]
  (let [decided (asked svc acting action resource)
        answer (verdict decided)]
    (when (= :anomalies.job-service/forbidden (anomaly/subtype answer))
      (injected/called :refusal-log refusal-log {:refusal/action action :refusal/acting acting
                                                 :refusal/resource resource :refusal/decision decided}))
    answer))

(defn ^{:stratum 1} own-run
  "A run of `workflow` that `acting` would own: what a submit, and a
   discovery entry, is decided on."
  [{:acting/keys [tenant-id principal-id]} workflow]
  {:resource/tenant-id tenant-id :resource/owner-id principal-id :resource/workflow (workflow-ref workflow)})

(defn ^{:stratum 1} run-in
  "The stored run `stored` as the Authorizer sees it: the tenant and owner
   of its scope, and the workflow it was admitted for."
  [{[tenant-id owner-id] :job-store/scope run :job-store/run}]
  {:resource/tenant-id (parse-uuid tenant-id)
   :resource/owner-id (parse-uuid owner-id)
   :resource/workflow (workflow-ref (:run/workflow run))})

(defn ^{:stratum 1} acting
  "The acting context `material` authenticates to, or `not-authenticated`
   when the Authenticator refuses it. Any other anomaly, such as an adapter
   fault, passes through."
  [{:keys [authenticator] :as svc} material]
  (let [identity (caller-identity/authenticate authenticator material)]
    (cond
      (not (anomaly/anomaly? identity)) (anomaly/let-ok [at (injected/now svc)] (tenancy/establish-acting identity at))
      (refused (:anomaly/type identity))
      (refusal/error :unauthorized :anomalies.job-service/not-authenticated :not-authenticated {})
      :else identity)))

(comment
  (let [acting {:acting/tenant-id (random-uuid) :acting/principal-id (random-uuid)}
        workflow {:id "implement" :version "1.0.0"}]
    [(scope acting) (own-run acting workflow)
     (run-in {:job-store/scope (scope acting) :job-store/run {:run/workflow workflow}})]))
