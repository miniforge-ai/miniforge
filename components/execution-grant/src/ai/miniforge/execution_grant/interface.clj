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
(ns ai.miniforge.execution-grant.interface
  "API surface class 1: internal EDN bounded effect authority, with current scope and liveness checks."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.admission-store :as admission-store]
   [ai.miniforge.execution-grant.attenuation :as attenuation]
   [ai.miniforge.execution-grant.breach :as breach]
   [ai.miniforge.execution-grant.boundary.issuance :as issuance-boundary]
   [ai.miniforge.execution-grant.boundary.opsv-authorization :as opsv-authorization]
   [ai.miniforge.execution-grant.boundary.results :as result]
   [ai.miniforge.execution-grant.constraints :as constraints]
   [ai.miniforge.execution-grant.core :as core]
   [ai.miniforge.execution-grant.eligibility :as eligibility]
   [ai.miniforge.execution-grant.issuance.policy :as issuance-policy]
   [ai.miniforge.execution-grant.lineage :as lineage]
   [ai.miniforge.execution-grant.messages :as msg]
   [ai.miniforge.execution-grant.model-owner :as model-owner]
   [ai.miniforge.execution-grant.opsv-profile :as opsv-profile]
   [ai.miniforge.execution-grant.opsv-scope-schema :as opsv-schema]
   [ai.miniforge.execution-grant.policy-apply-reservation :as apply-reservation]
   [ai.miniforge.execution-grant.policy-apply-scope :as apply-scope]
   [ai.miniforge.execution-grant.revocation :as revocation]
   [ai.miniforge.execution-grant.run-authority :as run-authority]
   [ai.miniforge.execution-grant.run-dispatch :as run-dispatch]
   [ai.miniforge.execution-grant.run-schema :as run-schema]
   [ai.miniforge.execution-grant.schema :as schema]
   [ai.miniforge.execution-grant.signature :as signature]
   [ai.miniforge.execution-grant.store :as store]
   [ai.miniforge.execution-grant.store-path :as path]
   [ai.miniforge.execution-grant.store-schema :as store-schema]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} effect-classes
  "The closed set of irreversible effects a grant may authorize."
  schema/effect-classes)

(def ^{:stratum 0} constraint-axes
  "Ceiling axes a grant may carry; every axis is an upper bound."
  schema/constraint-axes)

(def ^{:stratum 0} revocation-reasons
  "Why a grant was revoked, including the `:breach/*` for-cause set."
  schema/revocation-reasons)

(def ^{:stratum 0} ExecutionGrant
  "Closed Malli schema for a grant."
  schema/ExecutionGrant)

(def ^{:stratum 0} OpsvExperimentScope
  "Complete temporary staging authority bindings; not preflight, ownership, or provider proof."
  opsv-schema/Scope)

(def ^{:stratum 0} experiment-authority-required?
  "Whether an effect class/proposal requires explicit experiment authority; classification only, not permission."
  opsv-schema/experiment-effect?)

(def ^{:stratum 0} valid-experiment-proposal?
  "Check a typed staging proposal against its transaction class, ID and operation profile. Not grant authorization."
  opsv-profile/valid-proposal?)

(def ^{:stratum 0} policy-apply-authority-required?
  "Classify a permanent policy effect; neither the class nor the binding grants authority."
  apply-reservation/required?)

(def ^{:stratum 0} valid-policy-apply-proposal?
  "Check exact N10 intent bindings before journal admission, not authority to apply."
  apply-scope/valid-proposal?)

(defn ^{:stratum 0} valid?
  "Validate a value against the closed grant schema."
  [grant]
  (m/validate schema/ExecutionGrant grant))

(def ^{:stratum 0 :private true} invalid result/invalid)

(defn- ^{:stratum 0} policy-apply-unavailable []
  (anomaly/anomaly :unauthorized (msg/t :grant/policy-apply-reserved) {}))

(defn- ^{:stratum 0} valid-input?
  "True when `value` satisfies its component-boundary schema."
  [input-schema value]
  (m/validate input-schema value))

(defn- ^{:stratum 0} invalid-breach
  "Return malformed breach data as an invalid-input anomaly."
  [breach]
  (anomaly/sub-anomaly :invalid-input
                       :anomalies.execution-grant/invalid-breach
                       (msg/t :breach/invalid)
                       {:breach breach}))

(def ^{:stratum 0} revoked?
  "Local revocation stamp only; says nothing about ancestors."
  lineage/revoked?)

(def ^{:stratum 0} expired?
  "True when the grant has passed its expiry as of the given instant."
  lineage/expired?)

(def ^{:stratum 0} active?
  "True when the grant and every ancestor are live. The 2-arity form is
   root-only; pass a `lookup` to verify a delegated grant."
  lineage/active?)

(def ^{:stratum 0} ancestry
  "The lineage chain from a grant upward; a nil element marks an
   unresolvable ancestor."
  lineage/ancestry)

(def ^{:stratum 0} attenuates?
  "True when a child grant is a legal narrowing of its parent."
  attenuation/attenuates?)

(def ^{:stratum 0} attenuation-violations
  "Every axis on which a child fails to attenuate its parent."
  attenuation/violations)

(def ^{:stratum 0} check-signature
  "Verify an issued grant, propagating key access anomalies."
  signature/check-signature)

(def ^{:stratum 0} signed?
  "True only when a grant carries this runtime's signature over its issued
   fields. Effect commit refuses a grant for which this is false."
  signature/signed?)

(def ^{:stratum 0} authorize
  "The one check site: is this effect within its grant, as of now?
   Called at decide() and AGAIN at commit — a grant live at the first
   call and revoked before the second fails the second."
  opsv-authorization/authorize)

(def ^{:stratum 0} authorized?
  "True when an `authorize` result is `:authorized`."
  constraints/authorized?)

(def ^{:stratum 0} breaches
  "Ceilings a usage reading exceeds on a grant."
  constraints/breaches)

(def ^{:stratum 0} budget->constraints
  "Translate a legacy budget map into `:grant/constraints`."
  constraints/budget->constraints)

(def ^{:stratum 0} Breach
  "Closed Malli schema for a recorded breach."
  schema/Breach)

(def ^{:stratum 0} detections
  "How a breach came to light: :prevented (a gate refused first) or
   :detected (reconciliation found it after the effect)."
  schema/detections)

(def ^{:stratum 0} breach-history
  "Every recorded breach, optionally narrowed to one principal. Returns
   an anomaly rather than treating unreadable history as empty."
  breach/history)

(def ^{:stratum 0} permitted-ceiling
  "The highest ceiling a principal may now be granted on an axis, or nil
   for unbounded."
  eligibility/permitted-ceiling)

(def ^{:stratum 0} eligible?
  "May this principal be granted this effect class at these ceilings?"
  eligibility/eligible?)

(def ^{:stratum 0} issuance-policies
  "Runtime-owned issuance catalog keyed by effect class or explicit profile."
  issuance-policy/policies)

(def ^{:stratum 0} issue-for-effect
  "Issue narrow authority from a runtime-attested canonical request.
   Runtime composition supplies active workflow, exact effect/target and preflight.
   Principal, ceilings, expiry and delegation are policy-owned. Staging experiments
   require their explicit profile; this does not authenticate staging or ownership."
  issuance-boundary/issue-for-effect)

(def ^{:stratum 0} ModelAuthorityPin
  "Independently retained identity and local lock domain of a hosted authority store."
  admission-store/AuthorityPin)

(def ^{:stratum 0} ModelDispatchBackend
  "Physical store and lock domain recorded at hosted dispatch."
  admission-store/DispatchBackend)

(def ^{:stratum 0} model-owner-current?
  "Verify that the acquired model lock and both storage directories still match."
  model-owner/owner-current?)

(def ^{:stratum 0} with-model-store!
  "Run against the pinned grant directory and confirm the pin before returning."
  model-owner/with-current!)

(def ^{:stratum 0} with-model-grant-root!
  "Keep provision-grant revocation available when model spend storage is down."
  model-owner/with-grant-root!)

(def ^{:stratum 0} open-admission-store!
  "Open the configured grant root and confirm its shared durable identity."
  admission-store/open!)

(def ^{:stratum 0} model-control-directory
  "Pinned directory shared by hosted credentials, launches and policy."
  path/model-control-directory)

(def ^{:stratum 0} with-model-controls!
  "Check the pinned control directory and its generation around an operation."
  model-owner/with-controls!)

(def ^{:stratum 0} model-effect-directory
  "Path for spend records beneath the shared authority and ownership locks."
  path/model-effect-directory)

(def ^{:stratum 0} with-model-admission!
  "Hold the usual ordered grant admission locks and pass a check for their
   physical identities through the hosted spend claim."
  model-owner/with-admission!)

(def ^{:stratum 0} with-model-owner!
  "Hold the effect's ownership lock and pass its backend identity to run!.
   Recovery passes false for create? so a missing lock cannot prove a drain."
  model-owner/with-owner!)

(def ^{:stratum 0} model-recovery-allowed?
  "Verify the original lock domain or trusted evidence of owner cessation
   while holding the existing ownership lock."
  admission-store/recovery-allowed?)

(defn ^{:stratum 0} with-admission!
  "Run one short trusted admission under the same grant store lock as
   revoke-stored!. Lock the supplied UUIDs in deterministic order, and
   release them when the callback returns. Hosted dispatch also uses a
   distinct effect UUID as its recovery lock, held through settlement."
  [dir ids admit!]
  (if (and (string? dir) (not-empty dir) (vector? ids) (seq ids) (every? uuid? ids) (fn? admit!))
    (store/with-admission! dir ids admit!)
    (anomaly/anomaly :invalid-input (msg/t :store/read-failed) {})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} register-run-authority!
  "Reserve a fresh legacy run ID, or confirm its existing unbound active record.
   Missing state in a reserved directory and full stop cannot be re-registered.
   Requires a live storage qualification handle. This is not dispatch authority."
  [root id now]
  (let [args [root id now]]
    (if (valid-input? run-schema/RegisterArguments args)
      (run-authority/register! root id nil now)
      (invalid :run/invalid run-schema/RegisterArguments args))))

(defn ^{:stratum 1} read-run-authority
  "Return a legacy unbound :active/:full-stop record, or an anomaly; never infer
   permission from missing state. Consumers must check this again at dispatch."
  [root id]
  (let [args [root id]]
    (if (valid-input? run-schema/LookupArguments args)
      (run-authority/current root id nil)
      (invalid :run/invalid run-schema/LookupArguments args))))

(defn ^{:stratum 1} full-stop-run-authority!
  "Persist an irreversible stop for a legacy unbound run, including before late registration.
   Concurrent transitions return conflict; retry confirms the retained stop.
   The trusted host must first authorize and audit the intervention. This does
   not stop a runtime, recall requests, or itself fence existing dispatchers."
  [root request]
  (let [args [root request]]
    (if (valid-input? run-schema/StopArguments args)
      (run-authority/stop! root request)
      (invalid :run/invalid run-schema/StopArguments args))))

(defn ^{:stratum 1} with-run-attempt!
  "Class 1: verify the exact active owner under exclusion against transfer and
   durable stop. Pass the host's shared stop ref, never a fresh flag per call.
   The trusted prepare! must recheck grant, policy and revocation and return
   a zero-argument synchronous handoff or an anomaly. The coordinator claims
   before handoff. Observe completion outside this call and preserve evidence
   even on cleanup failure. The owner map does not authenticate a caller.
   Trusted adapters may budget one to four serial record operations including
   the snapshot (default one). Never derive this count from a request."
  ([root owner stopped? prepare!]
   (with-run-attempt! root owner stopped? prepare! 1))
  ([root owner stopped? prepare! record-count]
   (let [args [root owner stopped? prepare! record-count]]
     (if (valid-input? run-dispatch/Arguments args)
       (run-dispatch/invoke! root owner stopped? prepare! record-count)
       (invalid :run/invalid run-dispatch/Arguments args)))))

(defn ^{:stratum 1} register-identified-run-authority!
  "Reserve the UUID for the controller's already verified identity digest.
   An existing legacy, mismatched or fully stopped record cannot be rebound."
  [root id digest now]
  (let [args [root id digest now]]
    (if (valid-input? run-schema/BoundRegisterArguments args)
      (run-authority/register! root id digest now)
      (invalid :run/invalid run-schema/BoundRegisterArguments args))))

(defn ^{:stratum 1} read-identified-run-authority
  "Read the record bound to the exact verified identity, or refuse.
   This storage observation is not permission to dispatch."
  [root id digest]
  (let [args [root id digest]]
    (if (valid-input? run-schema/BoundLookupArguments args)
      (run-authority/current root id digest)
      (invalid :run/invalid run-schema/BoundLookupArguments args))))

(defn ^{:stratum 1} advance-run-attempt!
  "Persist a fresh attempt for an already verified, authorized controller.
   Supply :authority/unowned for first ownership or the exact current
   :authority/attempt for transfer. Returns the committed active record or
   an anomaly. An uncertain write requires reconciliation, not blind retry.
   This storage transition alone never authorizes dispatch."
  [root id digest expected]
  (let [args [root id digest expected]]
    (if (valid-input? run-schema/TransferArguments args)
      (run-authority/transfer! root id digest expected)
      (invalid :run/invalid run-schema/TransferArguments args))))

(defn ^{:stratum 1} full-stop-identified-run-authority!
  "Durably fence the exact identity digest after controller authorization and audit.
   No signature verification, dispatch serialization or containment occurs here."
  [root request]
  (let [args [root request]]
    (if (valid-input? run-schema/BoundStopArguments args)
      (run-authority/stop! root request)
      (invalid :run/invalid run-schema/BoundStopArguments args))))

(defn ^{:stratum 1} register!
  "API surface class 1: register a runtime-issued grant in trusted local storage.
   Create-only; a duplicate UUID returns conflict, never replaces authority.
   Both revocation fields must be nil. Results normalize timestamps to Instant.
   Records live under dir/grants, separate from breach-history files.
   Use a canonical root path; linked directory components are refused.
   Scope must round-trip through EDN. This does not issue or authenticate grants."
  [dir grant-record]
  (let [args [dir grant-record]]
    (if (valid-input? store-schema/RegisterArguments args)
      (store/register! dir grant-record)
      (invalid :store/invalid store-schema/RegisterArguments args))))

(defn ^{:stratum 1} current
  "API surface class 1: read current durable authority, nil when absent, or anomaly.
   Includes revocation state; expiry is still evaluated by authorize at use time."
  [dir id]
  (let [args [dir id]]
    (if (valid-input? store-schema/LookupArguments args)
      (store/current dir id)
      (invalid :store/invalid store-schema/LookupArguments args))))

(defn ^{:stratum 1} confirmed-issuance!
  "Confirm the unrevoked issuance file and its ancestry, then require the same
   current record. Returns that grant or an anomaly. For dispatch, hold
   with-admission! across this call, authorization and handoff. This does
   not authenticate the signature or check scope, expiry or spend."
  [dir id]
  (let [args [dir id]]
    (if (valid-input? store-schema/LookupArguments args)
      (store/confirmed-issuance! dir id)
      (invalid :store/invalid store-schema/LookupArguments args))))

(defn ^{:stratum 1} revoke-stored!
  "API surface class 1: persist revocation without changing issued scope.
   Sequential retries return the first revocation. Concurrent writers may return
   conflict; re-read current authority. Never restores a revoked grant."
  [dir id reason now]
  (let [args [dir id reason now]]
    (if (valid-input? store-schema/RevokeArguments args)
      (store/revoke! dir id reason now)
      (invalid :store/invalid store-schema/RevokeArguments args))))

(defn ^{:stratum 1} record-breach!
  "Append one breach to the history, or return an anomaly. One file per
   breach, never rewritten — append-only by construction."
  [dir breach-record]
  (if (valid-input? schema/Breach breach-record)
    (breach/record! dir breach-record)
    (invalid-breach breach-record)))

(defn ^{:stratum 1} revoke-for-cause!
  "Revoke a grant AND record the breach that caused it, or return an
   input or recording anomaly without revoking."
  [dir grant observation now]
  (let [arguments [grant observation now]]
    (if (valid-input? schema/RevokeForCauseArguments arguments)
      (revocation/revoke-for-cause! dir grant observation now)
      (invalid :breach/revocation-invalid
               schema/RevokeForCauseArguments
               arguments))))

(defn ^{:stratum 1} issue
  "Issue a root grant signed by the runtime key; id and issued-at are
   runtime-owned. Invalid boundary data, or a scope value the signature
   cannot encode, is returned as an `:invalid-input` anomaly, and a key
   that cannot load as its anomaly."
  ([opts] (issue opts (Instant/now)))
  ([opts now]
   (let [arguments [opts now]]
     (cond
       (not (valid-input? schema/IssueArguments arguments))
       (invalid :grant/input-invalid schema/IssueArguments arguments)

       (apply-reservation/required? (:effect-class opts) (:scope opts))
       (policy-apply-unavailable)

       :else (signature/sign (core/issue opts now))))))

(defn ^{:stratum 1} delegate
  "Cut an attenuated child grant from a runtime-signed parent, or refuse
   with a `:unauthorized` anomaly naming the widened axis. A parent the
   runtime did not sign is refused: signing its child would launder it. A
   scope value the signature cannot encode is an `:invalid-input` anomaly."
  ([parent opts] (delegate parent opts (Instant/now)))
  ([parent opts now]
   (let [arguments [opts now]]
     (cond
       (not (valid? parent))
       (invalid :grant/parent-invalid schema/ExecutionGrant parent)

       (not (valid-input? schema/DelegationArguments arguments))
       (invalid :grant/delegated-invalid schema/DelegationArguments arguments)

       (not (signature/signed? parent))
       (anomaly/anomaly :unauthorized (msg/t :grant/parent-unsigned)
                        {:grant/id (:grant/id parent)})

       (or (apply-reservation/required? (:grant/effect-class parent) (:grant/scope parent))
           (apply-reservation/required? (:grant/effect-class parent) (:scope opts)))
       (policy-apply-unavailable)

       :else (let [child (core/delegate parent opts now)]
               (if (anomaly/anomaly? child) child (signature/sign child)))))))

(defn ^{:stratum 1} revoke
  "Revoke a grant for a reason, preserving the record."
  ([grant reason] (revoke grant reason (Instant/now)))
  ([grant reason now]
   (let [arguments [reason now]]
     (cond
       (not (valid? grant))
       (invalid :grant/revoke-invalid schema/ExecutionGrant grant)

       (not (valid-input? schema/RevocationArguments arguments))
       (invalid :grant/revocation-invalid schema/RevocationArguments arguments)

       :else (core/revoke grant reason now)))))

(comment ::runtime-grants-are-not-authenticated-agent-output)
