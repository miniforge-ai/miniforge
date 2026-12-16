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
(ns ai.miniforge.worker-model.interface
  "API surface class 1. A trusted service dispatches a prepared native Codex model call."
  (:require
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.core :as core]
   [ai.miniforge.worker-model.hosted :as hosted]
   [ai.miniforge.worker-model.hosted-context :as context]
   [ai.miniforge.worker-model.hosted-workload :as workload]
   [ai.miniforge.worker-model.workload-credential :as credential]
   [ai.miniforge.worker-model.schema :as schema]
   [ai.miniforge.execution-grant.interface :as grant]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Profile "Pinned model, destination, policy revision and input limit." schema/profile)

(def ^{:stratum 0} Ports "Trusted authority, effect-store and provider ports." schema/ports)

(def ^{:stratum 0} proposal
  "Build the exact spend proposal for a trusted profile, authenticated worker and input.
   The proposal retains the input digest. Prepare and sign it before calling invoke!.
   The spend grant must be bound to the exact effect ID."
  binding/proposal)

(def ^{:stratum 0} invoke!
  "Invoke an existing signed spend effect using the runtime's pinned profile.
   authenticate! receives credentials and effect ID. It establishes the audience-bound
   worker and loads the invocation grant ID independently from trusted state.
   That grant is separate from the one used to admit the worker session.
   current-lease! returns the live lease and expiry from the trusted controller.
   A hosted invocation also passes the retained acting context as argument two.
   authorize! must affirm live policy, data eligibility and destination for the
   exact proposal and input at dispatch. generate! is the trusted provider adapter.
   Only confirmed text results are returned as text. Durable outcomes retain the
   provider reference and give a retry the original effect identity. The text-only
   adapter has no cost or token ceiling enforcement and refuses either ceiling."
  core/invoke!)

(def ^{:stratum 0} hosted-scope
  "Exact approval scope from the binding, pinned model profile and normalized input."
  context/scope)

(def ^{:stratum 0} hosted-approval-digest
  "Digest to sign as :envelope/model-approval-sha256."
  context/approval-digest)

(def ^{:stratum 0} hosted-ledger-sources
  "Live context! and policy! lookups over a trusted LedgerStore. The runtime
   publishes approvals at [:worker-model/context effect-id] and tenant policy
   at [:worker-model/policy tenant-id], using the ledger's revision checks."
  context/ledger-sources)

(defn ^{:stratum 0} hosted-authority
  "Compose the opt-in gateway's trusted ports. Supply the environment controller,
   durable credential ledger, grant and effect directories, clock and provider.
   context! reads current trusted {:approval {:context/scope scope
   :context/labels #{...} :context/grant-id id} :envelope signed-envelope}
   for the exact scope. policy! reads the tenant's current revision and allowed
   labels keyed by [destination model]. Use issue-credential! with the admitted
   acting context, binding and pinned profile during trusted workload setup."
  [{:keys [environment clock effect-directory grant-directory generate!] :as options}]
  (when (m/validate hosted/Options options)
    {:issue-credential! (partial workload/issue! options)
     :revoke-credential! (partial credential/revoke! options)
     :prepare! (partial hosted/prepare! options)
     :ports {:effect-directory effect-directory :clock clock :generate! generate!
             :authenticate! (partial hosted/authenticate! options)
             :current-credential! (partial workload/current options)
             :current-grant! (partial grant/current grant-directory)
             :current-lease! (fn [binding acting]
                               (credential/current-lease environment acting binding))
             :authorize! (partial hosted/authorize! options)}}))

(comment ::trusted-model-invocation)
