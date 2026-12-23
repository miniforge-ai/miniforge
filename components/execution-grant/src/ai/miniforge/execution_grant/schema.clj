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
(ns ai.miniforge.execution-grant.schema
  "The ExecutionGrant shape (Ariadne step 2a, §13.5): bounded authority
   to perform an irreversible effect, so authority stops being ambient.

   The schema is CLOSED, for the same reason DecisionEnvelope's is: a
   grant is a contract, not an open convention. An unknown key on a
   grant is a grant nobody can reason about.

   This subsumes N10 §6's `:capability/*` model — same object, Ariadne
   vocabulary. N10's spec text is rewritten as a profile of this
   interface in adoption step 4; it is not a second mechanism."
  (:require
   [ai.miniforge.execution-grant.policy-apply-reservation :as apply-reservation]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

;; Vocabulary
(def ^{:stratum 0} effect-classes
  "The closed vocabulary of irreversible effects, including reserved classes. Closed
   on purpose: an effect nobody enumerated is an effect nobody bounded,
   so a new effect class is a deliberate contract change, not a runtime
   surprise."
  [:effect/merge
   :effect/deploy
   :effect/spend
   :effect/push
   :effect/pr-create
   :effect/comment
   :effect/load-test
   apply-reservation/effect-class
   :effect/provision
   :effect/publish])

(def ^{:stratum 0} constraint-axes
  "Ceiling axes a grant may carry. Every axis is an upper bound: a
   smaller value is strictly more restrictive, which is what makes
   attenuation checkable by comparison."
  [:constraint/max-cost-usd
   :constraint/max-tokens
   :constraint/max-count])

(def ^{:stratum 0} revocation-reasons
  "Why a grant was revoked. `:revocation/superseded` and
   `:revocation/operator` are administrative; the `:breach/*` reasons
   are revocation FOR CAUSE and are what step 2e records against a
   principal's history."
  [:revocation/operator
   :revocation/superseded
   :revocation/parent-revoked
   :breach/cost-exceeded
   :breach/token-exceeded
   :breach/count-exceeded
   :breach/scope-violation])

;; Sub-schemas
(def ^{:stratum 0} Constraints
  "Ceilings on a grant. CLOSED, and every axis optional: an absent axis
   means unbounded on that axis, which is exactly why `delegate` refuses
   to let a child omit an axis its parent bounds.

   Expiry is deliberately NOT an axis here — `:grant/expires-at` is the
   single expiry authority. Two places to read a TTL is how a governance
   component ends up honoring the laxer one."
  [:map {:closed true}
   [:constraint/max-cost-usd {:optional true} number?]
   [:constraint/max-tokens {:optional true} nat-int?]
   [:constraint/max-count {:optional true} nat-int?]])

(def ^{:stratum 0} Scope
  "What the grant is bounded TO — repo, PR number, namespace, workflow
   run. Open by design: scope keys are domain-specific and a new one
   NARROWS, it never widens. Containment (not shape) is what
   `delegate` checks."
  [:map-of :keyword any?])

(def ^{:stratum 0} detections
  "How a breach came to light (Ariadne 2e).

   `:prevented` — a gate refused before the effect happened.
   `:detected`  — reconciliation found it afterwards; the effect already
                  occurred. Recording this as `:prevented` would claim a
                  gate that does not exist."
  [:prevented :detected])

;------------------------------------------------------------------------------ Layer 1

;; The grant
(def ^{:stratum 1} ExecutionGrant
  "CLOSED map — see ns docstring.

   `:grant/parent-id` is the lineage link: a delegated grant names the
   grant it was cut from, and `active?` WALKS that chain rather than
   trusting a local flag. That walk is what makes revoking a parent
   contain everything cut from it — the property that makes a delegated
   inner orchestrator boundable at all.

   `:grant/revoked-at` + `:grant/revocation-reason` record revocation as
   a STATE, not a deletion. A revoked grant stays readable: the audit
   question is not only what authority exists but what authority
   existed and why it ended."
  [:map {:closed true}
   [:grant/id :uuid]
   [:grant/principal :string]
   [:grant/effect-class (into [:enum] effect-classes)]
   [:grant/scope Scope]
   [:grant/constraints Constraints]
   [:grant/parent-id [:maybe :uuid]]
   [:grant/delegable? :boolean]
   [:grant/issued-at inst?]
   [:grant/expires-at inst?]
   [:grant/revoked-at [:maybe inst?]]
   [:grant/revocation-reason [:maybe (into [:enum] revocation-reasons)]]
   [:grant/signature {:optional true} signing/Signature]])

(def ^{:stratum 1} Breach
  "CLOSED record of one ceiling a principal exceeded (Ariadne 2e)."
  [:map {:closed true}
   [:breach/id :uuid]
   [:breach/principal :string]
   [:breach/grant-id :uuid]
   [:breach/effect-class (into [:enum] effect-classes)]
   [:breach/axis (into [:enum] constraint-axes)]
   [:breach/limit number?]
   [:breach/observed number?]
   [:breach/detection (into [:enum] detections)]
   [:breach/at inst?]])

(def ^{:stratum 1} IssueOptions
  "Boundary input for issuing a root grant. The map remains open so
   runtime-owned grant fields in agent-shaped data are ignored rather
   than accepted as authority."
  [:map
   [:principal :string]
   [:effect-class (into [:enum] effect-classes)]
   [:scope {:optional true} Scope]
   [:constraints {:optional true} Constraints]
   [:delegable? {:optional true} :boolean]
   [:expires-at inst?]])

(def ^{:stratum 1} DelegationOptions
  "Boundary input for cutting a child grant. Effect class and lineage
   are deliberately absent because the runtime inherits both from the
   validated parent."
  [:map
   [:principal :string]
   [:scope {:optional true} Scope]
   [:constraints {:optional true} Constraints]
   [:delegable? {:optional true} :boolean]
   [:expires-at inst?]])

(def ^{:stratum 1} BreachObservation
  "Boundary input describing a constraint breach before the runtime
   adds grant identity and the observation instant."
  [:map {:closed true}
   [:axis (into [:enum] constraint-axes)]
   [:limit number?]
   [:observed number?]
   [:detection (into [:enum] detections)]])

(def ^{:stratum 1} RevocationArguments
  "Revocation reason plus the runtime-owned revocation instant."
  [:tuple (into [:enum] revocation-reasons) inst?])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} IssueArguments
  "Issue options plus the runtime-owned issuance instant."
  [:tuple IssueOptions inst?])

(def ^{:stratum 2} DelegationArguments
  "Delegation options plus the runtime-owned issuance instant."
  [:tuple DelegationOptions inst?])

(def ^{:stratum 2} RevokeForCauseArguments
  "Grant, observation, and runtime-owned instant for for-cause revocation."
  [:tuple ExecutionGrant BreachObservation inst?])
