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
(ns ai.miniforge.caller-identity.schema
  "The values that cross the two identity ports: authentication material, the
   authenticated caller and principal, run actions, the run acted on and its workflow,
   and a decision."
  (:require
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} actions
  "Miniforge's run actions. An identity adapter maps its own roles onto these."
  #{:run/submit :run/read :run/control :run/approve :run/accept})

(def ^{:stratum 0} NonBlank [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} max-policy-revision-length
  "The longest policy revision miniforge accepts. The job API echoes a revision on the wire,
   where approvals bind to it, and in logs, so its size has a bound."
  256)

(def ^{:stratum 0} Material
  "OPEN. A request's authentication material. Every request asserts the principal it
   acts for; each adapter adds, and checks, the keys it authenticates with."
  [:map [:material/principal-id :uuid]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Action (into [:enum] actions))

(def ^{:stratum 1} WorkflowRef
  "CLOSED. The published workflow a run runs, by id and version."
  [:map {:closed true}
   [:workflow/id NonBlank]
   [:workflow/version NonBlank]])

(def ^{:stratum 1} PolicyRevision
  "Opaque to miniforge: whatever the adapter names its policy version with, such as a
   content hash, a bundle version or an etag. Visible ASCII only, 1 to
   `max-policy-revision-length` characters, so the job API can carry it."
  [:re (re-pattern (format "\\A[\\x21-\\x7E]{1,%d}\\z" max-policy-revision-length))])

(def ^{:stratum 1} Authenticated
  "CLOSED. A tenancy Identity plus the authenticated caller that acts for its principal,
   so `tenancy/establish-acting` takes it as is."
  [:map {:closed true}
   [:identity/caller NonBlank]
   [:identity/tenant tenancy/Tenant]
   [:identity/principal tenancy/Principal]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Resource
  "CLOSED. The run an action is on: its tenant, the principal that owns it,
   and the workflow it runs. Every run action names a workflow, so a call
   that leaves it out is refused rather than decided for every workflow."
  [:map {:closed true}
   [:resource/tenant-id :uuid]
   [:resource/owner-id :uuid]
   [:resource/workflow WorkflowRef]])

(def ^{:stratum 2} Decision
  "CLOSED. Whether the action is allowed, why, and the policy revision that decided it."
  [:map {:closed true}
   [:decision/allowed? :boolean]
   [:decision/reason :keyword]
   [:decision/policy-revision PolicyRevision]])

(comment
  (sort actions)
  (last Resource)
  max-policy-revision-length)
