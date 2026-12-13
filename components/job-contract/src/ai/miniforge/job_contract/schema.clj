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
(ns ai.miniforge.job-contract.schema
  "Request bodies of the /v1 job API and the scalars responses share with
   them (API surface class 3; see docs/architecture/job-service-api.md).

   A job is a run of a published miniforge workflow. Every map is closed.
   No request field names a tenant, role, scope, grant, entitlement,
   approval state or acceptance: identity and authorization plug in
   through the `caller-identity` ports, which own miniforge's run actions.
   A body that claims one has an unknown field and is refused. Caller
   `inputs` and control values are data, never authority."
  (:require
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.job-contract.messages :as msg]
   [ai.miniforge.job-contract.spelling :as spelling]
   [clojure.set :as set]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} api-versions
  "Body revisions of /v1 this service accepts. A minor revision only adds
   optional request fields, so a body names the revision it was written to."
  #{"1.0"})

(def ^{:stratum 0} Name
  "Lowercase name of a workflow, gate or schema, 1 to 64 characters."
  [:re #"\A[a-z0-9](?:[a-z0-9._-]{0,62}[a-z0-9])?\z"])

(def ^{:stratum 0} WorkflowVersion
  "A workflow's `MAJOR.MINOR.PATCH` version, as its definition declares it."
  [:re #"\A(?:0|[1-9][0-9]{0,8})\.(?:0|[1-9][0-9]{0,8})\.(?:0|[1-9][0-9]{0,8})\z"])

(def ^{:stratum 0} Sha256Hex [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} Revision [:int {:min 0}])

(def ^{:stratum 0} Cursor
  "Where a reader is in a run's event history, as the service spells it:
   the number of events read, a dot, then the run's history hash after
   them. A client passes it back as given. At most 18 digits, so every
   position it can hold fits a long."
  [:re #"\A(?:0|[1-9][0-9]{0,17})\.[0-9a-f]{64}\z"])

(def ^{:stratum 0} Resources
  "Limits a job asks for. The server refuses one above its own ceiling
   and applies its default for one left out. CPU in thousandths of a core
   and memory in MiB, the two limits OCI runtimes and Kubernetes both take."
  [:map {:closed true}
   [:cpu-millicores {:optional true} pos-int?]
   [:memory-mib {:optional true} pos-int?]])

(def ^{:stratum 0} Text
  "Free text a caller attaches, such as a cancel reason: 2000 characters
   at most, enough for a sentence or two and short enough to log whole."
  [:and [:string {:min 1 :max 2000}] [:fn {:error/message (msg/t :schema/blank-text)} (complement str/blank?)]])

(def ^{:stratum 0} Json
  "Any JSON value as the wire reader returns it: string keys, vector
   arrays, integers as longs or bigints, decimals as BigDecimal so no
   digit is lost. A number beyond a double's range is refused, since a
   client reading numbers as doubles would get infinity. So is a ratio:
   the reader never makes one, and Cheshire writes one as a double,
   dropping digits. Its JSON Schema document says only `number`, since
   JSON cannot write an infinite bound."
  [:schema {:registry {"json-value" [:or :nil :boolean
                                     [:and {:json-schema {:type "number"}}
                                      number? [:fn {:error/message (msg/t :schema/ratio)} (complement ratio?)]
                                      [:> ##-Inf] [:< ##Inf]]
                                     :string
                                     [:vector [:ref "json-value"]]
                                     [:map-of :string [:ref "json-value"]]]}}
   "json-value"])

(def ^{:stratum 0} control-rules
  "Per control kind: the run action it takes, one of the `caller-identity`
   actions; the payload keys it requires and permits; and the
   expected-state keys it must bind to besides the job revision."
  {:cancel              {:action :run/control :requires #{} :permits #{:reason} :binds #{}}
   :input               {:action :run/control :requires #{:value} :permits #{:value} :binds #{}}
   :approval-decision   {:action :run/approve :requires #{:decision} :permits #{:decision :reason}
                         :binds #{:approval-id :policy-revision}}
   :acceptance-decision {:action :run/accept :requires #{:decision} :permits #{:decision :reason}
                         :binds #{:candidate-hash :policy-revision}}})

(def ^{:stratum 0} decisions
  "The decisions an approval or acceptance decision carries."
  [:approve :reject])

(defn ^{:stratum 0} enum
  "An enum of kebab-case keywords, spelled snake_case on the wire."
  [& values]
  (into [:enum {:decode/json spelling/->kebab :encode/json spelling/->snake}] values))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ApiVersion (into [:enum] (sort api-versions)))

(def ^{:stratum 1} JsonObject [:map-of :string Json])

(def ^{:stratum 1} WorkflowRef
  "The published workflow a job runs, the one `mf run` would run."
  [:map {:closed true}
   [:id Name]
   [:version WorkflowVersion]])

(def ^{:stratum 1} ControlKind (apply enum (sort (keys control-rules))))

(def ^{:stratum 1} Decision (apply enum decisions))

(defn ^{:stratum 1} control-action
  "The action a control of `kind` takes, or nil for an unknown kind."
  [kind]
  (get-in control-rules [kind :action]))

(defn ^{:stratum 1} decision-kind?
  [kind]
  (contains? (get-in control-rules [kind :requires]) :decision))

(def ^{:stratum 1} Expected
  "The job state a control was decided against. The service refuses the
   control when that state has moved; a binding beyond what the kind
   needs only adds a reason to refuse. The policy revision is the
   Authorizer's own label, opaque to miniforge; the candidate hash is
   miniforge's content hash."
  [:map {:closed true}
   [:job-revision Revision]
   [:approval-id {:optional true} :uuid]
   [:candidate-hash {:optional true} Sha256Hex]
   [:policy-revision {:optional true} caller-identity/PolicyRevision]])

(def ^{:stratum 1} ControlPayload
  [:map {:closed true}
   [:decision {:optional true} (apply enum decisions)]
   [:value {:optional true} Json]
   [:reason {:optional true} Text]])

(defn- ^{:stratum 1} control-consistent?
  "True when the payload holds every key the kind requires and none it
   does not permit, and the expected state binds every key it needs."
  [{:keys [kind payload expected]}]
  (let [{:keys [requires permits binds]} (get control-rules kind)
        sent (set (keys payload))]
    (and (set/subset? requires sent)
         (set/subset? sent permits)
         (set/subset? binds (set (keys expected))))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} SubmitRequest
  "Body of `POST /v1/jobs`. The server checks `inputs` against the inputs
   the named workflow declares; here they are any JSON object."
  [:map {:closed true}
   [:api-version ApiVersion]
   [:workflow WorkflowRef]
   [:inputs JsonObject]
   [:resources {:optional true} Resources]])

(def ^{:stratum 2} ControlRequest
  "Body of `POST /v1/jobs/{run_id}/controls`. The kind fixes which payload
   fields the control carries and which job state it binds to."
  [:and
   [:map {:closed true}
    [:api-version ApiVersion]
    [:control-id :uuid]
    [:kind ControlKind]
    [:expected Expected]
    [:payload ControlPayload]]
   [:fn {:error/message (msg/t :schema/control-inconsistent)} control-consistent?]])

(comment
  (control-action :approval-decision)
  (decision-kind? :cancel))
