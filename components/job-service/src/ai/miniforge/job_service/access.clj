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
   authenticates to, the runs it owns, and the Authorizer's decision."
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

(defn ^{:stratum 0} own-run
  [{:acting/keys [tenant-id principal-id]}]
  {:resource/tenant-id tenant-id :resource/owner-id principal-id})

(defn ^{:stratum 0} run-in
  [[tenant-id owner-id]]
  {:resource/tenant-id (parse-uuid tenant-id) :resource/owner-id (parse-uuid owner-id)})

(defn ^{:stratum 0} allowed
  "The Authorizer's decision when it lets `acting` take `action` on
   `resource`; else `forbidden`, carrying only the decision's reason."
  [{:keys [authorizer]} acting action resource]
  (let [decision (caller-identity/authorize authorizer acting action resource)]
    (cond
      (anomaly/anomaly? decision) decision
      (:decision/allowed? decision) decision
      :else (refusal/error :unauthorized :anomalies.job-service/forbidden :forbidden
                           {:decision/reason (:decision/reason decision)}))))

;------------------------------------------------------------------------------ Layer 1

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
  (let [acting {:acting/tenant-id (random-uuid) :acting/principal-id (random-uuid)}]
    [(scope acting) (own-run acting) (run-in (scope acting))]))
