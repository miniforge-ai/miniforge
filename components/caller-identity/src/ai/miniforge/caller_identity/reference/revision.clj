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
(ns ai.miniforge.caller-identity.reference.revision
  "A tenant's policy revision under the reference adapter: the content hash of what
   decides in that tenant, which is its id, its members' grants and the workflows they
   cover, and the callers that act for its members. Display names and kinds are left
   out, and so is every other tenant, so editing them leaves the revision unchanged."
  (:require
   [ai.miniforge.caller-identity.reference.directory :as directory]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [ai.miniforge.content-hash.interface :as content-hash]
   [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} revision-scheme
  "Hashed with the slice, so that a change to the slice's shape changes every revision.
   v2 added the workflows each member's grants cover."
  :caller-identity.reference/policy-revision-v2)

(defn- ^{:stratum 0} delegation [member-ids [caller-id principals]]
  (let [delegated (set/intersection member-ids principals)]
    (when (seq delegated) [caller-id delegated])))

(defn- ^{:stratum 0} in-tenant? [tenant-id [_ member]]
  (= tenant-id (directory/tenant-id-of member)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} tenant-slice [directory tenant-id]
  (let [members (into {} (filter (partial in-tenant? tenant-id)) (:directory/members directory))
        member-ids (set (keys members))
        delegations (into {} (keep (partial delegation member-ids)) (:directory/callers directory))]
    {:tenant-id tenant-id
     :grants (update-vals members #(select-keys % [:member/own-runs :member/tenant-runs :member/workflows]))
     :delegations delegations}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} policy-revision [directory tenant-id]
  (if (get-in directory [:directory/tenants tenant-id])
    (content-hash/content-hash [revision-scheme (tenant-slice directory tenant-id)])
    (refusal/refusal :not-found :anomalies.caller-identity/unknown-tenant {:tenant/id tenant-id})))

(comment
  revision-scheme
  (policy-revision {:directory/tenants {} :directory/members {} :directory/callers {}} (random-uuid)))
