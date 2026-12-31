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
(ns ai.miniforge.event-stream.interface.events
  "Workflow, agent, gate, task, listener, control, chain, and control-plane event constructors."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.chain-draft-model :as chain-model]
   [ai.miniforge.event-stream.chain-event-draft :as chain-draft]
   [ai.miniforge.event-stream.core :as core]
   [ai.miniforge.event-stream.compound-events :as compound]
   [ai.miniforge.event-stream.gate-events :as gate-events]
   [ai.miniforge.event-stream.heartbeat-events :as heartbeat-events]
   [ai.miniforge.event-stream.phase-events :as phase-events]
   [ai.miniforge.event-stream.recovery-events :as recovery]
   [ai.miniforge.event-stream.workflow-entry-events :as workflow-entry]
   [ai.miniforge.event-stream.workflow-terminal-events :as workflow-terminal]
   [ai.miniforge.event-stream.workflow-terminal-fields :as workflow-terminal-fields]))

;------------------------------------------------------------------------------ Layer 0

;; Event constructors
(def ^{:stratum 0} checkpoint-location recovery/checkpoint-location)

(def ^{:stratum 0} checkpoint-written recovery/checkpoint-written)

(def ^{:stratum 0} checkpoint-write-failed recovery/checkpoint-write-failed)

(def ^{:stratum 0} machine-snapshot-written recovery/machine-snapshot-written)

(def ^{:stratum 0} machine-snapshot-write-failed recovery/machine-snapshot-write-failed)

(def ^{:stratum 0} workflow-resumed recovery/resumed)

(def ^{:stratum 0} workflow-spec-hash-mismatch recovery/spec-hash-mismatch)

(def ^{:stratum 0} workflow-started
  "Build and return a :workflow/started event envelope map. Multi-arity
   for the legacy 2/3-arg call shape; the opts arity may carry
   :routing/trigger-event-id so the automation-edge-correlator links the
   handler workflow back to its routing trigger. Current drafts require
   :workflow/intent in opts and do not reserve a sequence number."
  workflow-entry/workflow-started)

(def ^{:stratum 0} phase-started
  "Build and return a :workflow/phase-started event envelope map for the
   given phase keyword; optional context is attached as :phase/context.
   Current drafts require a fifth options argument with :phase/expected-agent."
  workflow-entry/phase-started)

(def ^{:stratum 0} phase-completed
  "Build and return a :workflow/phase-completed event envelope map.
   Records :phase/outcome (legacy default :success) and, when present on the
   result, duration, artifacts, error, transition-request, redirect-to,
   tokens, cost, meta, and termination-reason. Current drafts require explicit
   outcome, duration and artifacts; construction does not reserve a position."
  phase-events/phase-completed)

(def ^{:stratum 0} workspace-persisted
  "Build and return a :workspace/persisted event envelope map recording
   that a phase's worktree was archived to a checkpoint (phase, env-id,
   branch, commit-sha, bundle-path, persist-tier)."
  core/workspace-persisted)

(def ^{:stratum 0} agent-chunk
  "Build and return an :agent/chunk event envelope map carrying a
   streamed text delta for an agent; sets :chunk/done? when the optional
   done? flag is truthy."
  core/agent-chunk)

(def ^{:stratum 0} agent-status
  "Build and return an :agent/status event envelope map carrying a
   status-type keyword and human message for an agent."
  core/agent-status)

(def ^{:stratum 0} agent-tool-call
  "Build and return an :agent/tool-call event envelope map carrying the
   tool name(s) an agent invoked (:tool/name, :tool/names, :tool/call-id,
   :tool/args-preview). Legacy event kept for existing consumers."
  core/agent-tool-call)

(def ^{:stratum 0} agent-tool-call-started
  "Build and return an :agent/tool-call-started event envelope map
   marking the start of a tool call (:tool/name, :tool/names,
   :tool/args-digest, :tool/call-id); opens the latency span closed by
   tool-call-completed."
  core/agent-tool-call-started)

(def ^{:stratum 0} tool-call-completed
  "Build and return a :tool/call-completed event envelope map closing
   the latency span opened by agent-tool-call-started (:tool/call-id,
   :tool/result-digest, :tool/duration-ms, :tool/success?, :tool/error)."
  core/tool-call-completed)

(def ^{:stratum 0} phase-heartbeat
  "Build a heartbeat without publishing. Current streams require N3 §3.1.1
   liveness and explicit progress coverage; legacy streams retain tick fields.
   Current drafts acquire their journal sequence only on publication."
  heartbeat-events/phase-heartbeat)

(def ^{:stratum 0} workflow-completed
  "Build and return a :workflow/completed event envelope map carrying a
   status keyword and optional duration plus opts (tokens, cost,
   pr-info, pr-infos, evidence-bundle-id). Current drafts require :completed status,
   duration and evidence identity, and carry no competing status field."
  workflow-terminal/workflow-completed)

(def ^{:stratum 0} workflow-failed
  "Build and return a :workflow/failed event envelope map. Normalizes
   the error (Throwable, anomaly map, or plain map) into
   :workflow/failure-reason, :workflow/error-details,
   :workflow/anomaly-code and :workflow/retryable?. With :failure/class,
   opts may supply :failure/attribution. Invalid attribution is omitted.
   Current drafts require the class and may carry :workflow/failure-phase."
  workflow-terminal/workflow-failed)

(def ^{:stratum 0} valid-cancellation?
  "True for a cancel record :workflow/cancelled accepts: a non-blank
   requester, a source N3 names, and an action id for a :control-action
   source."
  workflow-terminal-fields/valid-cancellation?)

(def ^{:stratum 0} workflow-cancelled
  "Build and return a :workflow/cancelled event envelope map (N3): a run
   an operator stopped, reported apart from :workflow/completed and
   :workflow/failed. Takes the cancel's
   {:cancel/requested-by :cancel/source :action/id?} and the run's
   duration in ms. Returns an :invalid-input anomaly when the requester is
   not a non-blank string, the source is not one N3 names (:cli :api :tui
   :supervisor :control-action), a :control-action
   source has no :action/id uuid, or the duration is not a non-negative
   integer."
  workflow-terminal/workflow-cancelled)

(def ^{:stratum 0} llm-request
  "Build and return an :llm/request event envelope map for an LLM call
   (model, optional prompt-tokens); assigns a fresh :llm/request-id."
  core/llm-request)

(def ^{:stratum 0} llm-response
  "Build and return an :llm/response event envelope map for an LLM
   response correlated by request-id; optional metrics add
   completion/total tokens, duration, and cost."
  core/llm-response)

(def ^{:stratum 0} agent-started
  "Build and return an :agent/started event envelope map; optional
   context is attached as :agent/context."
  core/agent-started)

(def ^{:stratum 0} agent-completed
  "Build and return an :agent/completed event envelope map; optional
   result is attached as :agent/result."
  core/agent-completed)

(def ^{:stratum 0} agent-failed
  "Build and return an :agent/failed event envelope map; optional error
   becomes :agent/error and optional :failure/class is carried through."
  core/agent-failed)

(def ^{:stratum 0} gate-started
  "Build and return a :gate/started event envelope map; optional
   artifact-summary is attached as :gate/artifact-summary."
  core/gate-started)

(def ^{:stratum 0} gate-passed
  "Build and return a :gate/passed event envelope map; optional
   duration-ms is attached as :gate/duration-ms."
  core/gate-passed)

(def ^{:stratum 0} gate-failed
  "Build and return a :gate/failed event envelope map; optional
   violations become :gate/violations and optional :failure/class is
   carried through."
  core/gate-failed)

(def ^{:stratum 0} phase-decision
  "Carry the exact runtime DecisionEnvelope. Current streams receive a draft;
   legacy streams retain constructor-assigned positions. Retain drafts for retries."
  gate-events/phase-decision)

(def ^{:stratum 0} gate-rule-applied
  "Build and return a :gate/rule-applied event envelope map: per-rule
   policy evidence recording rule-id evaluated in phase with status
   (:passed, :failed, :skipped-by-phase, :not-applicable, :guidance). Optional
   extra carries :severity, :enforcement, and a NON-SENSITIVE
   :violation summary. Current streams receive sequence-free drafts."
  gate-events/gate-rule-applied)

(def ^{:stratum 0} tool-invoked
  "Build and return a :tool/invoked event envelope map for a tool an
   agent invoked; optional params-summary is attached as
   :tool/params-summary."
  core/tool-invoked)

(def ^{:stratum 0} tool-completed
  "Build and return a :tool/completed event envelope map; optional
   result-summary is attached as :tool/result-summary."
  core/tool-completed)

(def ^{:stratum 0} milestone-reached
  "Build and return a :workflow/milestone-reached event envelope map for
   a milestone-id; optional description overrides the default message."
  core/milestone-reached)

(def ^{:stratum 0} milestone-started
  "Build and return a :phase/milestone-started event envelope map for a
   milestone-id; optional description overrides the default message."
  core/milestone-started)

(def ^{:stratum 0} milestone-completed
  "Build and return a :phase/milestone-completed event envelope map for
   a milestone-id; optional description overrides the default message."
  core/milestone-completed)

(def ^{:stratum 0} milestone-failed
  "Build and return a :phase/milestone-failed event envelope map for a
   milestone-id; optional reason overrides the default message."
  core/milestone-failed)

(def ^{:stratum 0} task-state-changed
  "Build and return a :task/state-changed event envelope map recording a
   DAG task transitioning from-state to-state (:dag/id, :task/id,
   :task/from-state, :task/to-state); optional context as :task/context."
  core/task-state-changed)

(def ^{:stratum 0} task-frontier-entered
  "Build and return a :task/frontier-entered event envelope map for a
   DAG task entering the ready frontier; optional frontier-size as
   :task/frontier-size."
  core/task-frontier-entered)

(def ^{:stratum 0} task-skip-propagated
  "Build and return a :task/skip-propagated event envelope map for a DAG
   task skipped by upstream propagation; optional cause-task as
   :task/cause-task."
  core/task-skip-propagated)

(def ^{:stratum 0} inter-agent-message-sent
  "Build and return an :agent/message-sent event envelope map for a
   message from one agent to another (:from-agent/id, :to-agent/id);
   optional message-type as :message/type."
  core/inter-agent-message-sent)

(def ^{:stratum 0} inter-agent-message-received
  "Build and return an :agent/message-received event envelope map for a
   message received by an agent (:from-agent/id, :to-agent/id); optional
   message-type as :message/type."
  core/inter-agent-message-received)

(def ^{:stratum 0} meta-loop-halt-requested
  "Build and return a :meta-loop/halt-requested event envelope map recording a
   meta-agent's REFUSE: :halt/halting-agent and :halt/reason-code (RefusalReason);
   optional opts add :halt/detail and :workflow/phase."
  core/meta-loop-halt-requested)

(def ^{:stratum 0} listener-attached
  "Build and return a :listener/attached event envelope map for a
   listener id; optional listener-type and capability as :listener/type
   / :listener/capability."
  core/listener-attached)

(def ^{:stratum 0} listener-detached
  "Build and return a :listener/detached event envelope map for a
   listener id; optional reason as :listener/reason."
  core/listener-detached)

(def ^{:stratum 0} annotation-created
  "Build and return an :annotation/created event envelope map for an
   advisory annotation from a listener (:listener/id,
   :annotation/type); optional content as :annotation/content."
  core/annotation-created)

(def ^{:stratum 0} control-action-requested
  "Build and return a :control-action/requested event envelope map
   (:action/id, :action/type); optional requester as :action/requester."
  core/control-action-requested)

(def ^{:stratum 0} control-action-executed
  "Build and return a :control-action/executed event envelope map for an
   action id; optional result as :action/result."
  core/control-action-executed)

(defn ^{:stratum 0} create-chain-event-draft
  "Construct a validated v2 chain draft from explicit run/definition identity and
   lifecycle fields. Optional opts supply envelope identity metadata. Retain the
   draft for retries. No sequencing, admission, redaction, authority, or publication."
  [stream event-type payload & [opts]]
  (anomaly/let-ok [prepared (chain-model/prepare event-type payload)]
    (chain-draft/create stream prepared opts)))

(def ^{:stratum 0} chain-started
  "Build and return a :chain/started event envelope map (chains are not
   workflow-scoped, so :workflow/id is nil) carrying :chain/id and
   :chain/step-count."
  compound/chain-started)

(def ^{:stratum 0} chain-step-started
  "Build and return a :chain/step-started event envelope map carrying
   :chain/id, :step/id, :step/index, and :step/workflow-id.
   Optional final opts accept :workflow/id for child identity and legacy sequencing."
  compound/chain-step-started)

(def ^{:stratum 0} chain-step-completed
  "Build and return a :chain/step-completed event envelope map carrying
   :chain/id, :step/id, and :step/index.
   Optional final opts accept :workflow/id for child identity and legacy sequencing."
  compound/chain-step-completed)

(def ^{:stratum 0} chain-step-failed
  "Build and return a :chain/step-failed event envelope map carrying
   :chain/id, :step/id, :step/index, and :chain/error; optional
   :failure/class and :workflow/id in the final options map."
  compound/chain-step-failed)

(def ^{:stratum 0} chain-completed
  "Build and return a :chain/completed event envelope map carrying
   :chain/id, :chain/duration-ms, and :chain/step-count."
  compound/chain-completed)

(def ^{:stratum 0} chain-failed
  "Build and return a :chain/failed event envelope map carrying
   :chain/id, :chain/failed-step, and :chain/error; optional
   :failure/class."
  compound/chain-failed)

;; OCI container event constructors
(def ^{:stratum 0} container-started
  "Build and return an :oci/container-started event envelope map for a
   container id; optional opts add :oci/image-digest and
   :oci/trust-level."
  core/container-started)

(def ^{:stratum 0} container-completed
  "Build and return an :oci/container-completed event envelope map
   carrying :oci/container-id and :oci/exit-code; optional duration-ms
   as :oci/duration-ms."
  core/container-completed)

;; Capsule egress event constructors (N11-delta-2 §5.8.2)
(def ^{:stratum 0} capsule-open-egress
  "Build and return a :capsule/open-egress event envelope map naming, as
   :capsule/id, a governed capsule that may reach any host, with
   :egress/status :open (it reports open egress) or :unconfirmed (it
   reports none)."
  core/capsule-open-egress)

;; Workspace fallback event constructors
(def ^{:stratum 0} workspace-fallback
  "Build and return a :workspace/fallback event envelope map naming, as
   :workspace/environment-id, a worktree that was not made at its base,
   with the executor's record as :workspace/fallback."
  core/workspace-fallback)

;; Tool supervision event constructors
(def ^{:stratum 0} tool-use-evaluated
  "Build and return a :supervision/tool-use-evaluated event envelope map
   capturing a supervisor's decision on a tool-use request (:tool/name,
   :supervision/decision); optional opts add :supervision/reasoning,
   :supervision/meta-eval?, :supervision/confidence, :workflow/phase."
  core/tool-use-evaluated)

;; Control plane event constructors
(def ^{:stratum 0} cp-agent-registered
  "Build and return a :control-plane/agent-registered event envelope map
   for an external agent registering with the control plane (:cp/agent-id,
   :cp/vendor); optional opts add name, external-id, capabilities,
   metadata, tags, heartbeat-interval-ms."
  core/cp-agent-registered)

(def ^{:stratum 0} cp-agent-heartbeat
  "Build and return a :control-plane/agent-heartbeat event envelope map
   (:cp/agent-id, :cp/status); optional opts add :cp/task and
   :cp/metrics."
  core/cp-agent-heartbeat)

(def ^{:stratum 0} cp-agent-state-changed
  "Build and return a :control-plane/agent-state-changed event envelope
   map recording an agent's normalized state transition (:cp/agent-id,
   :cp/from-status, :cp/to-status)."
  core/cp-agent-state-changed)

(def ^{:stratum 0} cp-decision-created
  "Build and return a :control-plane/decision-created event envelope map
   for an agent's decision request (:cp/agent-id, :cp/decision-id,
   :cp/summary); optional priority-or-opts add priority, type, context,
   options, deadline."
  core/cp-decision-created)

(def ^{:stratum 0} cp-decision-resolved
  "Build and return a :control-plane/decision-resolved event envelope
   map for a human-resolved decision (:cp/decision-id, :cp/resolution);
   optional comment as :cp/comment."
  core/cp-decision-resolved)

(def ^{:stratum 0} intervention-requested
  "Build and return a :supervisory/intervention-requested event envelope
   map, merging the intervention map into the envelope."
  core/intervention-requested)

(def ^{:stratum 0} intervention-state-changed
  "Build and return a :supervisory/intervention-state-changed event
   envelope map for an InterventionRequest lifecycle change
   (:intervention/id, :intervention/state); optional opts carry the
   many :intervention/* detail fields (from-state, type, target-type,
   target-id, requested-by, justification, outcome, ...)."
  core/intervention-state-changed)

;; PR scoring event constructors (N5-delta-2 §4.1)
(def ^{:stratum 0} pr-created
  "Build and return a :pr/created event envelope map for a
   workflow-owned PR (:pr/repo, :pr/number, :pr/url, :pr/branch);
   optional title, author, merge-order. Lets consumers attach a PR to
   its owning workflow run."
  core/pr-created)

(def ^{:stratum 0} pr-scored
  "Build and return a :pr/scored event envelope map carrying PR scoring
   results (:pr/readiness, :pr/risk, :pr/policy, :pr/recommendation —
   any subset). Not inherently workflow-scoped; opts :workflow/id scopes
   it to a run."
  core/pr-scored)

;; Routing trigger event constructors (N5-delta-4 §4.2)
(def ^{:stratum 0} pr-monitor-review-comments-arrived
  "Build and return a :pr-monitor/review-comments-arrived event envelope
   map (:workflow/id nil — PR-scoped) for new review comments on an owned
   PR (:pr/repo, :pr/number, :comments/count); optional agent-session-id
   as :comments/agent-session-id."
  core/pr-monitor-review-comments-arrived)

(def ^{:stratum 0} pr-monitor-ci-failed
  "Build and return a :pr-monitor/ci-failed event envelope map
   (:workflow/id nil) for a CI status reaching a non-success terminal
   state on an owned PR (:pr/repo, :pr/number, :ci/check-name,
   :ci/conclusion). :ci/conclusion is an open keyword."
  core/pr-monitor-ci-failed)

(def ^{:stratum 0} standards-review-posted
  "Build and return a :standards-review/posted event envelope map
   (:workflow/id nil) for a standards-review comment on a PR (:pr/repo,
   :pr/number, :review/severity). :review/severity is an open keyword;
   optional affected-workflow-run-id as :affected/workflow-run-id."
  core/standards-review-posted)

;; Zettelkasten lifecycle event constructors (miniforge-fleet
;; Phase E.3 outbox path).
(def ^{:stratum 0} zettel-promoted
  "Build and return a :zettel/promoted event envelope map emitted when a
   zettel revision transitions to :trusted and becomes eligible to ride
   the Fleet event log. Carries the zettel's revision-keyed identity and
   content; Fleet-share intent (:fleet/shareable, :fleet/share-scope,
   :privacy/classification) rides through from the zettel when present.
   Args: stream, workflow-id, zettel map, oss-version; optional opts
   carry envelope identity (:org/id, :workspace/id, :repo/id,
   :auth/context)."
  core/zettel-promoted)

;; Reliability metric event constructors (N3 §3.17)
(def ^{:stratum 0} sli-computed
  "Build and return a :reliability/sli-computed event envelope map
   (:workflow/id nil) for an SLI value computed over a rolling window
   (:sli/name, :sli/value, :sli/window); optional opts add :sli/tier and
   :sli/dimensions."
  core/sli-computed)

(def ^{:stratum 0} slo-breach
  "Build and return a :reliability/slo-breach event envelope map
   (:workflow/id nil) for a missed SLO target (:slo/sli-name,
   :slo/target, :slo/actual, :slo/tier, :slo/window)."
  core/slo-breach)

(def ^{:stratum 0} error-budget-update
  "Build and return a :reliability/error-budget-update event envelope
   map (:workflow/id nil) for recomputed error budget state
   (:budget/tier, :budget/sli, :budget/remaining, :budget/burn-rate,
   :budget/window)."
  core/error-budget-update)

(def ^{:stratum 0} dependency-health-updated
  "Build and return a :dependency/health-updated event envelope map
   (:workflow/id nil) for a changed dependency health projection,
   merging the dependency map; optional previous-status as
   :dependency/previous-status."
  compound/dependency-health-updated)

(def ^{:stratum 0} dependency-recovered
  "Build and return a :dependency/recovered event envelope map
   (:workflow/id nil) for a dependency returning to healthy, merging the
   dependency map; optional previous-status as
   :dependency/previous-status."
  compound/dependency-recovered)

(def ^{:stratum 0} degradation-mode-changed
  "Build and return a :reliability/degradation-mode-changed event
   envelope map (:workflow/id nil) for a degradation-mode transition
   (:degradation/from, :degradation/to, :degradation/trigger)."
  core/degradation-mode-changed)

(def ^{:stratum 0} safe-mode-entered
  "Build and return a :safe-mode/entered event envelope map (:workflow/id
   nil) recording safe-mode activation (:safe-mode/trigger); optional
   details as :safe-mode/trigger-details."
  core/safe-mode-entered)

(def ^{:stratum 0} safe-mode-exited
  "Build and return a :safe-mode/exited event envelope map (:workflow/id
   nil) recording safe-mode deactivation (:safe-mode/exited-by,
   :safe-mode/justification, :safe-mode/duration-ms,
   :safe-mode/workflows-queued)."
  core/safe-mode-exited)

;; Meta-loop event constructors
(def ^{:stratum 0} meta-loop-cycle-completed
  "Build and return a :meta-loop/cycle-completed event envelope map
   (:workflow/id nil), merging the summary map (signals, diagnoses,
   proposals counts)."
  core/meta-loop-cycle-completed)

(def ^{:stratum 0} meta-loop-cycle-failed
  "Build and return a :meta-loop/cycle-failed event envelope map
   (:workflow/id nil) for an unhandled meta-loop exception
   (:meta-loop/error, :meta-loop/error-class)."
  core/meta-loop-cycle-failed)

;; Observer / knowledge failure event constructors
(def ^{:stratum 0} observer-signal-failed
  "Build and return an :observer/signal-failed event envelope map for a
   failure forwarding a signal to the meta-loop (:observer/error)."
  core/observer-signal-failed)

(def ^{:stratum 0} knowledge-synthesis-failed
  "Build and return a :knowledge/synthesis-failed event envelope map
   (:workflow/id nil) for a pattern-synthesis failure (:knowledge/error)."
  core/knowledge-synthesis-failed)

(def ^{:stratum 0} knowledge-promotion-failed
  "Build and return a :knowledge/promotion-failed event envelope map
   (:workflow/id nil) for a learning-promotion failure
   (:knowledge/error)."
  core/knowledge-promotion-failed)

;; Agent stream-stall and session event constructors (GROUP 1+4, GROUP 2)
(def ^{:stratum 0} agent-stream-stalled
  "Build and return an :agent/stream-stalled event envelope map
   indicating the agent output stream has gone silent past the gap
   threshold (:workflow/phase, :stream/gap-duration-ms, :agent/backend).
   Consumed by the self-healing supervisor."
  core/agent-stream-stalled)

(def ^{:stratum 0} agent-session-captured
  "Build and return an :agent/session-captured event envelope map
   recording the backend session id from the initial handshake
   (:workflow/phase, :agent/backend, :agent/session-id). Must be emitted
   before the first tool call so resume-on-kill has a valid session id."
  core/agent-session-captured)

;; Repository intelligence event constructors (RN-19/20)
(def ^{:stratum 0} repo-index-quality-measured
  "Build and return a :repo-index/quality-measured event envelope map
   (:workflow/id nil) emitted when the index quality tracker (RN-19)
   samples the composite quality score for a named index
   (:index/id, :index/quality-score, :index/coverage, :index/staleness-ms);
   optional opts add :index/measured-at."
  core/repo-index-quality-measured)

(def ^{:stratum 0} repo-index-coverage-changed
  "Build and return a :repo-index/coverage-changed event envelope map
   (:workflow/id nil) emitted when the index quality tracker (RN-20)
   detects that coverage for a named index changed beyond the configured
   threshold (:index/id, :index/previous-coverage, :index/coverage);
   optional opts add :index/changed-files."
  core/repo-index-coverage-changed)
