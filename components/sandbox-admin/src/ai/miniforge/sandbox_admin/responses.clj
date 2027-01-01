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
(ns ai.miniforge.sandbox-admin.responses
  "What the portal needs from each v1 response. N5 fixes the routes and the
   mutation bodies; these are the response fields the pages read. A response
   missing a required field is reported as incompatible, never guessed at.
   Fields the portal does not read are ignored."
  (:require
   [ai.miniforge.sandbox-admin.schema :as schema]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Operation
  "GET /v1/operations/{id}"
  [:map
   [:operationId :uuid] [:operationRevision nat-int?] [:action :string] [:state :string]
   [:requestedAt schema/Time] [:changedAt schema/Time] [:cancellable :boolean]
   [:environmentId {:optional true} schema/Reference] [:reasonCode {:optional true} schema/Reference]])

(def ^{:stratum 0} Capabilities
  "GET /v1/capabilities. The operator's `id` tells callers apart, because names may repeat."
  [:map
   [:apiVersion [:= "1.0"]]
   [:sandboxEventVersions [:and [:vector :string] [:fn #(boolean (some #{"1.0"} %))]]]
   [:operations [:vector :string]]
   [:target [:map [:id schema/Reference] [:name :string] [:mode :string]]]
   [:tenant schema/Named]
   [:operator schema/Named]])

(def ^{:stratum 0} Definitions
  "GET /v1/definitions"
  [:map [:definitions
         [:vector [:map [:id :string] [:version :string] [:project schema/Named] [:isolation :string]
                   [:lifetimeSeconds pos-int?] [:data schema/Data] [:description {:optional true} :string]]]]])

(def ^{:private true :stratum 0} ResolvedData
  "A plan's data with the versions and digest N16 pins for its kind. A kind not
   listed here is refused, because the portal could not show what it is."
  (let [pinned (fn [& fields] (into [:map [:kind :string]] fields))
        version [:string {:min 1}]]
    [:multi {:dispatch :kind}
     ["static" (pinned [:fixture version] [:schemaVersion version] [:sha256 schema/Digest])]
     ["synthetic" (pinned [:profile version] [:seed int?] [:schemaVersion version] [:generatorVersion version] [:clock schema/Time])]
     ["empty" (pinned)]]))

(def ^{:stratum 0} EnvironmentSummary
  [:map
   [:environmentId schema/Reference] [:name :string] [:project schema/Named] [:definition :string] [:owner [:map [:name :string]]]
   [:state :string] [:access :string] [:cleanup :string] [:expiresAt schema/Time] [:observedAt {:optional true} schema/Time]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Plan
  "POST /v1/plans"
  [:map
   [:planRef schema/Reference] [:planDigest schema/Digest] [:project schema/Named] [:definition :string] [:definitionVersion :string]
   [:sourceRevision [:string {:min 1}]] [:access [:= "private"]]
   [:services [:vector {:min 1} [:map [:name :string] [:artifact :string]]]]
   [:data ResolvedData]
   [:isolation [:map [:requested [:enum "shared-kernel" "dedicated-kernel"]] [:available :boolean]]]
   [:limits schema/Limits] [:lifetimeSeconds pos-int?] [:egress [:enum "none" "restricted"]] [:preview :boolean] [:cost schema/Cost]])

(def ^{:stratum 1} Environments
  "GET /v1/environments"
  [:map [:environments [:vector EnvironmentSummary]] [:nextCursor {:optional true} schema/Reference]])

(def ^{:stratum 1} Environment
  "GET /v1/environments/{id}. `actions` lists the verbs the caller may use now."
  (mu/merge
   EnvironmentSummary
   [:map
    [:revision nat-int?]
    [:cloneDestinations {:optional true} [:vector schema/Named]]
    [:leaseId {:optional true} schema/Reference] [:leaseGeneration {:optional true} pos-int?]
    [:isolation [:map [:requested :string] [:observed {:optional true} :string]]]
    [:services [:vector [:map [:name :string] [:status :string]]]]
    [:verification :string]
    [:checks {:optional true}
     [:vector [:map [:scope schema/Text] [:check schema/Text] [:status :string] [:evidenceRef {:optional true} schema/Text] [:missingReason {:optional true} schema/Text]]]]
    [:data schema/Data]
    [:previews [:vector [:map [:previewId schema/Reference] [:status :string] [:expiresAt schema/Time]
                         [:url {:optional true} :string]]]]
    [:cost schema/Cost]
    [:actions [:set :string]]
    [:operations [:vector [:map [:operationId :uuid] [:action :string] [:state :string] [:changedAt schema/Time]]]]]))
