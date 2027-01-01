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
(ns ai.miniforge.sandbox-admin.client
  "The v1 Sandbox API calls the portal makes, one function each. Every answer
   is a checked body, or a map whose `:problem` says why there is none."
  (:require
   [ai.miniforge.sandbox-admin.preview :as preview]
   [ai.miniforge.sandbox-admin.responses :as responses]
   [ai.miniforge.sandbox-admin.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Accepted [:map [:operationId :uuid]])

(defn ^{:stratum 0} problem [answer] (:problem answer))

(defn- ^{:stratum 0} usable
  "Every accepted change leads to a status page. Environment controls
   also need inspection to review the revision before submission."
  [offered]
  (let [ops (set offered)]
    (cond-> ops
      (not (ops "status")) (disj "create" "cancel")
      (not (and (ops "status") (ops "inspect"))) (disj "clone" "reset" "preview" "revoke-preview" "destroy"))))

(defn ^{:stratum 0} definitions [session] (wire/fetch session "/v1/definitions" responses/Definitions))

(defn ^{:stratum 0} environments [session cursor]
  (wire/fetch session (cond-> "/v1/environments" cursor (str "?cursor=" cursor)) responses/Environments))

(defn ^{:stratum 0} operation [session id] (wire/fetch session (str "/v1/operations/" id) responses/Operation))

(defn ^{:stratum 0} plan! [session key arguments]
  (wire/submit! session "/v1/plans" responses/Plan key {:arguments arguments}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} capabilities [session]
  (let [offer (wire/fetch session "/v1/capabilities" responses/Capabilities)]
    (if (problem offer) offer (update offer :operations usable))))

(defn ^{:stratum 1} create! [session key arguments]
  (wire/submit! session "/v1/environments" Accepted key {:arguments arguments}))

(defn ^{:stratum 1} environment [session id]
  (let [env (wire/fetch session (str "/v1/environments/" id) responses/Environment)]
    (if (problem env) env (preview/visible session id env))))

(defn ^{:stratum 1} act!
  "Request `verb` on environment `id` at the revision, and for a fenced verb
   the lease, that the person reviewed."
  [session key id verb fence arguments]
  (wire/submit! session (str "/v1/environments/" id "/actions/" verb) Accepted key (assoc fence :arguments arguments)))

(defn ^{:stratum 1} cancel! [session key id revision]
  (wire/submit! session (str "/v1/operations/" id "/cancel") Accepted key {:arguments {:operationRevision revision}}))
