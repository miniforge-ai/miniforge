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
(ns ai.miniforge.effect-transaction.interface
  "API surface class 1: internal EDN durable effect transactions and commit-time authority."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.attempt :as attempt]
   [ai.miniforge.effect-transaction.boundary.provider-dispatch :as dispatch]
   [ai.miniforge.effect-transaction.boundary.current-commit :as current]
   [ai.miniforge.effect-transaction.core :as core]
   [ai.miniforge.effect-transaction.envelope-signature :as envelope-signature]
   [ai.miniforge.effect-transaction.guarded-commit :as guarded]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.persistence :as persistence]
   [ai.miniforge.effect-transaction.record :as record]
   [ai.miniforge.effect-transaction.reconcile :as reconcile]
   [ai.miniforge.effect-transaction.schema :as schema]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.effect-transaction.workflow-commit :as workflow]
   [ai.miniforge.execution-grant.interface :as grant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} states
  "Transaction lifecycle states."
  schema/states)

(def ^{:stratum 0} terminal-states
  "States needing no reconciliation."
  schema/terminal-states)

(def ^{:stratum 0} reconcilable-states
  "States whose true outcome must be settled by asking the world."
  schema/reconcilable-states)

(def ^{:stratum 0} EffectTransaction
  "Closed Malli schema for a transaction record."
  schema/EffectTransaction)

(def ^{:stratum 0} provider-dispatch-diagnostics
  "Construct closed provider diagnostics from localized unconfirmed and invalid-input messages,
   optionally followed by a known-not-submitted message, or return an invalid-input anomaly."
  dispatch/diagnostics)

(def ^{:stratum 0} call-with-provider-dispatch!
  "Run a trusted unary synchronous dispatch callback around at most one provider attempt.
   Accept dispatch and operation, optionally closed provider-owned localized diagnostics.
   The two-argument form uses this component's system catalog; providers may preserve their own.
   Operation returns its provider report or anomaly; a confirmed report cannot be replaced.
   Reject repeated, cross-thread and escaped thunk attempts; close admission on return.
   Exceptions without confirmation yield failed-before-attempt or unknown-after-attempt data.
   Preserve interruption. This does not establish N4/N8 admission, grant validity or durability."
  dispatch/call)

(def ^{:stratum 0} call-with-provider-handoff!
  "Run a trusted synchronous admission callback around at most one start.
   Start returns an owned transport handle, or nil only if nothing was sent.
   Start owns cleanup until it returns the handle. The observer owns cleanup
   thereafter and runs exactly once after admission returns or unwinds.
   Admit and start are unary and zero-arg respectively; observe accepts the
   handle. Optional diagnostics are the same as call-with-provider-dispatch!.
   Before-start refusal and uncertainty after launch remain distinct.
   This is not run ownership, admission authority, durability, or a stop fence."
  dispatch/call-handoff)

(def ^{:stratum 0} read-record
  "Read one persisted record by UUID, nil, or an input/storage anomaly."
  store/read-record)

(def ^{:stratum 0} confirm-unowned!
  "Confirm the file and directory, then reread the exact expected effect.
   Supply an absolute private directory and a trusted record returned by this
   component. Hold exclusive operation ownership across publication and
   confirmation. Refusals carry :reason and the valid :effect/id when known.
   Correct the cause before retrying confirmation. Never repeat the effect.
   Hosted records require their existing owner-specific protocol."
  record/confirm-unowned!)

(def ^{:stratum 0} list-records
  "Every persisted record under a directory, or a storage anomaly."
  store/list-records)

(def ^{:stratum 0} valid?
  "True when `t` satisfies the closed EffectTransaction schema."
  core/valid?)

(def ^{:stratum 0} sign-envelope
  "Sign the decision envelope that allows an effect with the runtime key.
   Pass the result to `propose!` as `:envelope`; commit refuses a proposal
   without a signed allowing envelope."
  envelope-signature/sign)

(def ^{:stratum 0} envelope-signed?
  "True only when an envelope carries this runtime's signature."
  envelope-signature/signed?)

(def ^{:stratum 0} check-envelope-signature
  "Verify the runtime envelope, propagating key access anomalies."
  envelope-signature/check-signature)

(def ^{:stratum 0} save-signed-proposal!
  "Publish or compare-and-set a still-proposed signed effect. The host owns
   the stable invocation identity and verifies it before replacing authority."
  record/save-signed-proposal!)

(defn ^{:stratum 0} commit-guarded!
  "Claim the exact expected proposal in a trusted, synchronous admission.
   Admission calls claim! with the locked current grant and a final
   permit! check. permit! returns true or a live :admission/expires-at
   deadline. Delivery requires the exact claim! result and a durable
   claim. A refusal or unconfirmed publication settles the claim as
   unsent if it is still owned. An unconfirmed settlement returns an
   unknown outcome with the effect ID. The provider runs after the
   host releases the grant locks."
  [dir expected clock admit! effect-fn]
  (guarded/commit! dir expected clock admit! effect-fn nil))

(def ^{:stratum 0} commit-workflow!
  "Class 1. Trusted host, effect directory and independently retained signed proposal.
   Bind :controller with protected storage and a qualified :runtime-custody pinned
   to the adapter used by the runtime for grants and effects. The host also supplies
   :pin with root and subject, :owner, :issued-id, shared :stopped? ref and :clock.
   The proposal must contain the four owner fields, keyword :effect/action and nonblank
   text :effect/target and :effect/payload. The nondelegable grant scopes that exact
   proposal and effect ID. Supply :grant-directory as the canonical protected grant store.
   Confirm issuance under its revocation lock. :authorize? checks claims, current grant
   and durable record under live policy and revocation exclusion through submission.
   :submit! takes the committing record and returns an immediate effect report.
   Never wait for completion in this turn. Reconcile uncertain outcomes separately."
  workflow/commit!)

(def ^{:stratum 0} attempt-id
  "The deterministic effect id of attempt n at an effect basis:
   (attempt-id basis n)."
  attempt/attempt-id)

(def ^{:stratum 0} attempt-ids
  "The id of every attempt an effect basis may have, first to last:
   (attempt-ids basis)."
  attempt/attempt-ids)

(def ^{:stratum 0} free-attempt-id
  "The id of the first attempt at an effect basis with no record in a
   store: (free-attempt-id dir basis). Returns an anomaly when the store
   cannot be read or the attempts are exhausted."
  attempt/free-attempt-id)

(def ^{:stratum 0} with-record-lock
  "Call a function of no arguments while this process holds the file lock of
   an id in a store: (with-record-lock dir id f). Returns what it returns, or
   at once a :conflict anomaly when another process holds the lock, or a
   storage anomaly. A dead process holds none. `f` must not change the record
   with that id, which takes the same lock. On POSIX a second call for an id in
   one JVM drops the first one's lock, so the caller keeps threads apart."
  persistence/with-record-lock)

(def ^{:stratum 0} propose!
  "Create a durable proposal without replacing an existing effect ID."
  core/propose!)

(def ^{:stratum 0} commit!
  "Reload the durable proposal, authorize its scope and one-operation count,
   atomically mark :committing, run the effect, and record what it reported.
   Caller usage is ignored. An Exception is :unknown-outcome, never :failed;
   a JVM Error propagates after the durable claim. Governed OPSV effects
   refuse legacy snapshots and unenforced markers."
  core/commit!)

(def ^{:stratum 0} reconcile!
  "Reload a durable unsettled record, ask the external system what happened,
   and record the answer, mismatch included."
  core/reconcile!)

(def ^{:stratum 0} commit-current!
  "API surface class 1: trusted-process runtime commit, returning EDN or anomaly.
   Load by UUID, resolve its named grant, then read the clock and authorize.
   lookup-grant (UUID -> current grant) and clock (() -> Instant) are runtime
   ports, never model-supplied functions. They must return anomalies on failure.
   effect-fn receives the exact :committing record after its durable claim.
   Unavailable authority leaves the proposal intact. Denied authority records
   failure. No unenforced-authority path exists. Delegated grants fail closed.
   The six-argument form inserts an independently runtime-retained issued grant UUID
   before lookup-grant. Refuse a different recorded grant before lookup, clock or claim,
   even if both grants would authorize identical scope. Never derive the pin from the
   reloaded transaction. The five-argument form retains its existing behavior.
   This recheck does not lock the grant store against subsequent revocation."
  current/commit!)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reconcile-owned!
  "Reload and probe an owned effect only under its existing ownership lock.
   A busy lock returns a conflict while the dispatcher is still active.
   Retry confirmation for a saved terminal outcome without another probe."
  [owner id probe! now]
  (let [dir (grant/model-effect-directory owner)
        owner-id (:store/id owner)
        unavailable (record/unresolved (msg/t :reconcile/no-answer) {:effect/id id})]
    (grant/with-model-owner! owner id false
      (fn [backend]
        (let [current? (partial grant/model-owner-current? owner id backend)]
          (anomaly/let-ok [current (store/read-record dir id)]
            (if (and (= owner-id (:effect/owner-store-id current))
                     (grant/model-recovery-allowed? owner (:effect/dispatch-backend current) backend id)
                     (current?))
              (anomaly/let-ok [settled (if (terminal-states (:effect/state current))
                                         current
                                         (reconcile/reconcile! dir {:effect/id id} probe! now owner-id current?))
                               _ (store/confirm-exact! dir settled)]
                (if (current?) settled unavailable))
              unavailable)))))))
