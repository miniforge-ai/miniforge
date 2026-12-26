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
(ns ai.miniforge.job-service.interface
  "API surface class 1 (internal EDN): the hosted job service core (#2508),
   over the identity ports, a job store and a workflow catalog; an HTTP base
   maps its answers onto /v1. Each answer is a value or an anomaly: a port
   that throws anything but an Error answers a fault; an Error propagates.
   A refusal a caller can act on carries `:job-service/error`, the
   job-contract code its response sends."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service.acceptance-reconciliation :as acceptance]
   [ai.miniforge.job-service.artifact-content :as artifact-content]
   [ai.miniforge.job-service.cancel-reconciliation :as cancel]
   [ai.miniforge.job-service.catalog :as catalog]
   [ai.miniforge.job-service.ceiling :as ceiling]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.evidence :as evidence]
   [ai.miniforge.job-service.inputs :as inputs]
   [ai.miniforge.job-service.paging :as paging]
   [ai.miniforge.job-service.provider-control :as provider-control]
   [ai.miniforge.job-service.provider-control-kinds :as provider-kinds]
   [ai.miniforge.job-service.recovery :as recovery]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.service :as ops]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface.protocol :as store]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} authenticator? [x] (satisfies? identity/Authenticator x))

(defn- ^{:stratum 0} authorizer? [x] (satisfies? identity/Authorizer x))

(defn- ^{:stratum 0} job-store? [x] (satisfies? store/JobStore x))

(defn- ^{:stratum 0} job-runner? [value] (satisfies? runner/JobRunner value))

(defn- ^{:stratum 0} empty-input-document? [descriptor] (empty? (:input-schema descriptor)))

(defn ^{:stratum 0} describe
  "The `ServiceDescriptor` `GET /v1` answers, for any principal `material`
   authenticates to; else `not-authenticated`."
  [svc material]
  (ops/describe svc material))

(defn ^{:stratum 0} schema
  "The JSON Schema document of the /v1 body named `schema-name`, as the JSON
   text `GET /v1/schemas/{name}` answers, for any principal `material`
   authenticates to. An unknown name is `not-found`; else
   `not-authenticated`. A document leaves open what its schema checks with
   a function, such as which payload fields a control kind takes; the
   service checks those."
  [svc material schema-name]
  (ops/schema svc material schema-name))

(defn ^{:stratum 0} workflows
  "The published workflows the principal `material` authenticates to may
   run: each catalog entry the Authorizer lets it submit a run of, in
   catalog order, one decision per entry. An Authorizer fault on any entry
   is the answer. `not-authenticated` when the Authenticator refuses
   `material`."
  [svc material]
  (ops/workflows svc material))

(defn ^{:stratum 0} submit!
  "`{:job-service/job j :job-service/created? b}`: the `Job` record of the
   run that `body`, SubmitRequest JSON text, admits under `idempotency-key`
   for the principal `material` authenticates to. In order: authenticate,
   read the body against the /v1 contract, ask the Authorizer for
   `:run/submit` on a run of the workflow it names that the principal would
   own, check that the catalog publishes that workflow, check that it asks
   for no resource above its ceiling, and admit through the store. A
   workflow the Authorizer refuses answers `unknown-workflow` exactly as an
   unpublished one does, so no caller learns that a workflow it may not
   run exists. The tenant and principal come from the authenticated
   answer; the contract refuses a body naming either. Once the store holds
   the run, the winning submission asks the runner to queue it. A runner
   refusal leaves the job admitted for recovery.

   A retry with the same key and body replays: `created?` is false, and
   the Job is the run as it is now when the Authorizer lets the principal
   read the run. Otherwise the answer is `{:job-service/run-id id
   :job-service/created? false}`, the run's id and nothing else. The same
   key with another body is `key-conflict` and admits nothing.
   The key is required; one the store does not take is `invalid-request`.
   Else a refusal: `not-authenticated`, `unsupported-version`,
   `invalid-request`, `unknown-workflow`, `above-ceiling`, or
   `not-write-ready` when the store does not take the write."
  [svc material idempotency-key body]
  (ops/submit! svc material idempotency-key body))

(defn ^{:stratum 0} inspect
  "The `Job` record of run `run-id`, a UUID, for the principal `material`
   authenticates to. Any other id is `invalid-request`. An unknown id, a
   run in another tenant and a run the Authorizer does not let the
   principal read, its workflow considered, all answer the same
   `not-found`, carrying only the id asked for. Reads go to the store
   whether or not it takes writes. A configured approval authority can
   supplement the inspected Job with verified pending gates."
  [svc material run-id]
  (ops/inspect svc material run-id))

(defn ^{:stratum 0} events
  "The `EventsPage` of run `run-id` after `cursor`, the wire cursor text a
   page answered: its events oldest first, at most the page size, and the
   cursor to pass next. A nil `cursor` reads from the start; an empty page
   means none are newer. Access answers as `inspect` does. A cursor past
   the end is `cursor-ahead`. One whose history hash is not the run's at
   its position is `cursor-diverged`, and the reader reads again from nil.
   A malformed cursor is `invalid-request`. `cursor-expired` cannot occur
   until the store drops old events. Each page reads and hashes the whole
   history, so reading n events in pages of p costs O(n²/p)."
  [svc material run-id cursor]
  (ops/events svc material run-id cursor))

(defn ^{:stratum 0} readiness
  "`{:readiness/write? b}`: true when the configured probes both confirm
   durable writes and resolved worker ownership, and the runner confirms its
   required stores. Read operations remain
   available when the store can still answer them."
  [svc]
  (ops/readiness svc))

(defn ^{:stratum 0} control-write-ready?
  "Trusted control recovery requires the job store and current ownership."
  [svc]
  (write/store-ready? svc))

(defn ^{:stratum 0} queue-control!
  "Store a control acknowledged as queued. A trusted target check must
   confirm the current ownership, approval and target before recording it.
   Reconciliation advances effects separately."
  [svc material run-id body]
  (control/queue! svc material run-id body))

(defn ^{:stratum 0} reconcile-acceptance!
  "Reconcile one recorded acceptance control within a trusted supervisor's
   stored scope. The application adapter rechecks live authority and records
   its decision idempotently against the same control and candidate."
  [svc scope run-id control-id]
  (acceptance/advance! svc scope run-id control-id))

(defn ^{:stratum 0} inspect-control
  "Read the status of a control when the caller can read its run."
  [svc material run-id control-id]
  (control/inspect svc material run-id control-id))

(defn ^{:stratum 0} artifacts
  "Artifact references for a readable run, from the trusted evidence reader."
  [svc material run-id]
  (evidence/read-record svc material run-id {:evidence/operation :artifacts} contract/Artifacts))

(defn ^{:stratum 0} artifact
  "One reference from a readable run's artifact collection."
  [svc material run-id artifact-id]
  (if (uuid? artifact-id)
    (evidence/read-record svc material run-id {:evidence/operation :artifact :evidence/artifact-id artifact-id}
                          contract/ArtifactRef)
    (refusal/error :invalid-input :anomalies.job-service/invalid-request :invalid-request {})))

(defn ^{:stratum 0} receipts
  "Receipt references for a readable run, from the trusted evidence reader."
  [svc material run-id]
  (evidence/read-record svc material run-id {:evidence/operation :receipts} contract/Receipts))

(defn ^{:stratum 0} reconcile-provider-control!
  "Reconcile a queued input, active cancellation or approval through a
   trusted supervisor. The supplied scope must equal the full stored scope."
  [svc scope run-id control-id]
  (provider-control/advance! svc scope run-id control-id))

(defn ^{:stratum 0} reconcile-prestart-cancel!
  "Advance one pre-start cancellation from a trusted supervisor. Apply or
   verify one durable transition at a time within the given stored scope."
  [svc scope run-id control-id]
  (cancel/advance! svc scope run-id control-id))

(defn ^{:stratum 0} recover-admitted!
  "Retry durable admissions in the trusted supervisor's `scope`, oldest
   first. `authorize!` must affirm the stored scope, workflow, run ID and
   policy revision before any enqueue. Returns individual results or an
   anomaly when the scope cannot be listed. A live or lost running attempt
   is outside this operation."
  [svc scope authorize!]
  (recovery/admitted! svc scope authorize!))

(defn ^{:stratum 0} recover-admitted-run!
  "Try a supervisor's candidate using its full scope and run ID. Re-read
   the stored admission and obtain current authority before enqueue."
  [svc scope run-id authorize!]
  (cond
    (not (fn? authorize!))
    (refusal/refusal :invalid-input :anomalies.job-service/recovery-authorizer-required {})
    (not (and (vector? scope) (seq scope) (uuid? run-id)))
    (refusal/refusal :invalid-input :anomalies.job-service/invalid-request {})
    :else (recovery/admitted-run! svc scope run-id authorize!)))

(defn ^{:stratum 0} recover-running-run!
  "Try a running candidate using its full stored scope and current authority."
  [svc scope run-id authorize!]
  (cond
    (not (fn? authorize!))
    (refusal/refusal :invalid-input :anomalies.job-service/recovery-authorizer-required {})
    (not (and (vector? scope) (seq scope) (uuid? run-id)))
    (refusal/refusal :invalid-input :anomalies.job-service/invalid-request {})
    :else (recovery/running-run! svc scope run-id authorize!)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ports-schema
  "What `service` takes, for a catalog of at most `max-workflows`
   workflows. `:workflows` is the catalog of published workflows. Supply
   an empty `:input-schema` on each entry and declare supported inputs
   with `:input-shapes`, a map from workflow references to Malli object
   schemas with string property keys. Discovery uses the generated JSON
   Schema. A workflow without a declared shape accepts a JSON object.
   `:ceilings` caps each
   resource limit a submit asks for, and `:paging` sizes a page of
   events. `:now` returns the current `Instant` and `:run-id` a new run
   id. `:refusal-log` is called with the record of each request the
   Authorizer refuses, a submit, inspect or events call: `:refusal/action`,
   `:refusal/acting`, `:refusal/resource` and `:refusal/decision`, which
   holds the reason no caller is told; its answer is ignored. Discovery's
   filter and a replay's read check log nothing, since neither refuses
   what the caller asked for. Left out,
   they are the shipped ceilings and paging, the system clock, a random
   UUID and a log that keeps nothing. `:runner` queues newly admitted runs.
   `:store-write-ready?` and `:ownership-ready?` are required zero-argument
   probes. Each returns literal true only with current evidence of durable
   write availability or resolved worker ownership, respectively. They
   gate submissions and execution claims along with any runner write-readiness
   probe. A probe must be bounded.
   Optional :confirm-control-target! receives (acting job request), where
   job is the public Job projection and request is the decoded ControlRequest.
   It must check the current target, ownership and any applicable approval
   binding against trusted application state. Return literal true to confirm,
   false for a stale or denied binding, or an anomaly for an unknown outcome.
   Without this callback new controls fail with not-write-ready.
   Optional :read-control-proof! and :apply-provider-control! are a
   trusted pair. Supply both or neither. Both receive the full stored scope, run ID, attempt and
   immutable control intent and its digest. The effect call also supplies
   the confirmed current revision, which can include subsequent queued
   controls. Return a matching ControlProof, nil for confirmed absence, or an anomaly.
   A cancellation proof reader may return :anomalies.job-control/not-dispatched
   only for confirmed absence of any cancellation dispatch or admission.
   Optional :provider-control-kinds limits the pair to selected control kinds.
   Apply must verify the current authority, policy, run and target
   (including lease, approval and target revisions when applicable) at
   effect time, and deduplicate by scope, run and control ID. Both calls
   must be bounded.
   The optional :write-fence! receives an admission or claim thunk and a
   typed refusal. It synchronously returns one result, committing the thunk
   only while the deployment admits new work.
   The optional `:execution-log` receives enqueue, claim and outcome failures
   as run ID, stage and failure subtype. The optional `:evidence-reader`
   receives the authorized run ID, stored scope, operation and an artifact
   ID when requested. It returns the same run ID, scope and operation with
   `:evidence/body` containing the projected record, or an anomaly.
   A deployment enabling `:artifact-content-limit` also handles the
   `:artifact-content` operation. It receives the authorized artifact size
   and returns `{:artifact-id id :bytes byte-array}` in `:evidence/body`.
   :read-acceptance-proof! and :apply-acceptance! are a trusted pair.
   Both receive the stored scope, run id, and immutable control intent.
   Reading returns a correlated receipt, nil for confirmed absence, or an
   anomaly for unknown. Applying must recheck current authority, deduplicate
   by scope/run/control, and apply only to the bound target and policy
   revision. It returns the recorded receipt or an anomaly.
   Optional :read-pending-approvals! reads current gates for a binding
   containing the authorized principal, stored scope, run ID, run revision,
   and policy revision. Return exactly :approval/binding and
   :approval/pending, with the unchanged binding and up to 256 gates.
   Return an anomaly on an unknown outcome."
  [max-workflows]
  [:and
   [:map {:closed true}
    [:authenticator [:fn authenticator?]]
    [:authorizer [:fn authorizer?]]
    [:store [:fn job-store?]]
    [:store-write-ready? fn?]
    [:ownership-ready? fn?]
    [:confirm-control-target! {:optional true} fn?]
    [:read-control-proof! {:optional true} fn?]
    [:apply-provider-control! {:optional true} fn?]
    [:provider-control-kinds {:optional true} [:set (into [:enum] provider-kinds/supported)]]
    [:read-pending-approvals! {:optional true} fn?]
    [:read-acceptance-proof! {:optional true} fn?]
    [:apply-acceptance! {:optional true} fn?]
    [:write-fence! {:optional true} fn?]
    [:runner [:fn job-runner?]]
    [:evidence-reader {:optional true} fn?]
    [:artifact-content-limit {:optional true} [:int {:min 1 :max Integer/MAX_VALUE}]]
    [:workflows [:vector {:max max-workflows} [:and contract/WorkflowDescriptor [:fn empty-input-document?]]]]
    [:input-shapes {:optional true} [:map-of contract/WorkflowRef :any]]
    [:ceilings {:optional true} ceiling/Ceilings]
    [:paging {:optional true} paging/Paging]
    [:now {:optional true} fn?]
    [:run-id {:optional true} fn?]
    [:refusal-log {:optional true} fn?]
    [:execution-log {:optional true} fn?]]
   [:fn {:error/message (refusal/t :schema/provider-control-pair)}
    (fn [ports]
      (and (= (contains? ports :read-control-proof!) (contains? ports :apply-provider-control!))
           (or (not (contains? ports :provider-control-kinds)) (contains? ports :read-control-proof!))))]])

(defn ^{:stratum 1} artifact-content
  "Read the bytes of a run's artifact after confirming its scope and digest."
  [svc material run-id artifact-id]
  (anomaly/let-ok [reference (artifact svc material run-id artifact-id)]
    (artifact-content/read-bytes svc material run-id reference)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} service
  "A job service over `ports`, or an `invalid-ports` anomaly saying what is
   wrong with them, or a shipped config's load fault. The catalog holds at
   most the shipped `:max-workflows`, from `config/job-service/catalog.edn`."
  [ports]
  (anomaly/let-ok [settings catalog/shipped]
    (let [schema (ports-schema (:max-workflows settings))]
      (if (m/validate schema ports)
        (anomaly/let-ok [configured (inputs/configure ports)]
          (ops/configured configured))
        (let [explain (me/humanize (m/explain schema ports))]
          (refusal/refusal :invalid-input :anomalies.job-service/invalid-ports {:explain explain}))))))

(comment
  (require '[ai.miniforge.job-service.fixtures :as f])
  (let [svc (service (f/ports {}))
        job (:job-service/job (submit! svc (f/as "alice") "key-1" (f/body "a")))]
    [(workflows svc (f/as "carol")) (inspect svc (f/as "erin") (:run-id job)) (readiness svc)]))
