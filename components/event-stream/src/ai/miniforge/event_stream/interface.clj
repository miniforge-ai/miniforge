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
(ns ai.miniforge.event-stream.interface
  "API surface class 1: internal Clojure boundary for the event-stream component.
   TUI replay reads the file sink's Transit JSON as EDN event maps. Canonical
   workflow and evidence bundle IDs are UUIDs. No external wire format changes.
   Public API groups live under ai.miniforge.event-stream.interface.* namespaces,
   while this namespace remains the Polylith entrypoint."
  (:require
   [ai.miniforge.event-stream.interface.approval :as approval]
   [ai.miniforge.event-stream.interface.callbacks :as callbacks]
   [ai.miniforge.event-stream.interface.control :as control]
   [ai.miniforge.event-stream.interface.control-state :as control-state]
   [ai.miniforge.event-stream.interface.events :as events]
   [ai.miniforge.event-stream.interface.listeners :as listeners]
   [ai.miniforge.event-stream.interface.opsv :as opsv]
   [ai.miniforge.event-stream.interface.stream :as stream]
   [ai.miniforge.event-stream.digest :as digest]
   [ai.miniforge.event-stream.boundary.heartbeat :as heartbeat]
   [ai.miniforge.event-stream.layout-reader :as layout-reader]
   [ai.miniforge.event-stream.layout-replay :as layout-replay]
   [ai.miniforge.event-stream.layout-tail :as layout-tail]
   [ai.miniforge.event-stream.operator-requests :as operator-requests]
   [ai.miniforge.event-stream.reader :as reader]
   [ai.miniforge.event-stream.recovery-location-spec :as recovery-location]
   [ai.miniforge.event-stream.sinks :as sinks]
   [ai.miniforge.event-stream.sinks.cleanup :as cleanup]
   [ai.miniforge.event-stream.sinks.file :as file]
   [ai.miniforge.event-stream.sinks.naming :as naming]
   [ai.miniforge.event-stream.workflow-discovery :as discovery]
   [ai.miniforge.event-stream.timeline :as timeline]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} create-current-event-stream
  "Create a durable stream for the supported current profiles; see interface.stream."
  stream/create-current-event-stream)

(def ^{:stratum 0} current-event-stream?
  "Validate current stream structure, including closed streams; not availability or authority."
  stream/current-event-stream?)

(def ^{:stratum 0} legacy-event-stream?
  "Validate legacy stream structure without granting execution authority."
  stream/legacy-event-stream?)

(def ^{:stratum 0} current-journal-directory
  "Return a current stream's canonical journal directory, including after close. Not an authority check."
  stream/current-journal-directory)

(def ^{:stratum 0} close-current-event-stream!
  "Release a current stream's journal ownership; not a listener drain."
  stream/close-current-event-stream!)

;; ────────────────────────────────────────────────────────────────────────────
;; Stream lifecycle and control state
(def ^{:stratum 0} create-control-state
  "Create a control-state atom for driving workflow pause/resume/cancel
   from the CLI poller or TUI. Returns an atom holding
   {:paused false :stopped false :adjustments {}}."
  control-state/create-control-state)

(def ^{:stratum 0} pause!
  "Set the control-state atom's :paused flag true. Returns the new
   state map."
  control-state/pause!)

(def ^{:stratum 0} resume!
  "Clear the control-state atom's :paused flag (set false). Returns the
   new state map."
  control-state/resume!)

(def ^{:stratum 0} cancel!
  "Set the control-state atom's :stopped flag true. Returns the new
   state map. The 2-arity also records the cancel's
   {:cancel/requested-by :cancel/source :action/id?}; the first record is
   kept."
  control-state/cancel!)

(def ^{:stratum 0} cancellation
  "Return the first recorded cancel's
   {:cancel/requested-by :cancel/source :action/id?} map, or nil when no
   cancel recorded one."
  control-state/cancellation)

(def ^{:stratum 0} paused?
  "Return the boolean :paused flag from a control-state atom."
  control-state/paused?)

(def ^{:stratum 0} cancelled?
  "Return the boolean :stopped flag from a control-state atom."
  control-state/cancelled?)

(def ^{:stratum 0} create-event-stream
  "Create an event stream. Returns an atom holding the stream state
   (events vector, subscribers, filters, sinks, sequence numbers,
   quiesce fence, in-flight counter, optional snowflake generator).
   Optional opts map: :logger, :sinks (vector of sink fns), :config
   (builds sinks from config), :snowflake-generator (BD-2b event-id
   generator for lexically-sortable ids), :retention (bound on the
   in-memory history, e.g. `bounded-retention`; absent = unbounded)."
  stream/create-event-stream)

(def ^{:stratum 0} bounded-retention
  "Retention policy for a stream that lives for days (the web dashboard):
   per workflow, every lifecycle event, the newest health event per
   dependency and the newest 500 others, for the 100 most recently active
   workflows. Pass as `:retention` to
   `create-event-stream`; merge over it to change a limit."
  stream/bounded-retention)

(def ^{:stratum 0} compact-events
  "`(compact-events events policy)`: the events of `events` (a vector in
   publish order) that a retention policy such as `bounded-retention`
   keeps, still in publish order. For a reader that bounds history it
   loads from disk the way a bounded stream bounds its own. Pure."
  stream/compact-events)

(def ^{:stratum 0} prepare-current-publication
  "Prepare a supported current-write draft as [scope redacted-draft] or an anomaly.
   Includes full-stop requests, not their execution. See interface.stream for
   supported profiles. This grants no lifecycle authority or receipt."
  stream/prepare-current-publication)

(def ^{:stratum 0} create-event-draft
  "Construct an uncommitted envelope without a sequence number. No publication,
   redaction, or admission occurs; retain this draft across publication retries.
   Do not pass an uncommitted draft to the legacy publish! API."
  stream/create-event-draft)

(def ^{:stratum 0} create-envelope
  "Build an event envelope map with an atomically-assigned per-workflow
   sequence number. Returns a map carrying :event/type, :event/id (a
   uuid? — snowflake-encoded when the stream has a generator, else
   random), :event/timestamp, :event/version, :event/sequence-number,
   :workflow/id, :message, plus any identity fields from the opts arity
   (:org/id, :workspace/id, :repo/id, :auth/context, :event/parent-id,
   :agent/id, :agent/instance-id)."
  stream/create-envelope)

(def ^{:stratum 0} continue-sequence!
  "`(continue-sequence! stream workflow-id persisted-events)`: start
   `workflow-id`'s sequence numbers on `stream` (from `create-event-stream`)
   after the highest one in `persisted-events`, the events earlier
   processes published for that run. A resumed run continues its original
   sequence (N3 §3.21). Never lowers the stream's counter. Pass the same id
   value the run's events are built with. Returns the next sequence number."
  stream/continue-sequence!)

(def ^{:stratum 0} publish!
  "Publish an event to the stream: fan out to sinks, append to the
   in-memory log, fan out to matching subscribers, log. Returns the
   published event map. If the event's workflow has been quiesced
   (BD-2a), short-circuits and returns a {:rejected? true :reason
   :workflow-quiesced :workflow-id ... :event-type ...} map without
   running sinks or subscribers."
  stream/publish!)

(def ^{:stratum 0} publish-persisted!
  "Like publish!, but returns the result only when the event was persisted.
   A current stream's receipt passes through. On a legacy stream an anomaly or
   rejection passes through, and the event passes only when the stream has a
   durable sink (the file sink) and every durable sink wrote it; otherwise an
   :unavailable anomaly with :publication/reason :no-durable-sink or
   :sink-write-failed."
  stream/publish-persisted!)

(def ^{:stratum 0} durable-sink
  "Mark a legacy-stream sink as persisting each event it returns from without
   throwing, so publish-persisted! can count it."
  stream/durable-sink)

(def ^{:stratum 0} replay!
  "Deliver an event another process already stored to a legacy stream's
   log and subscribers without its sinks (also for publishes to this
   stream meanwhile). A current stream returns an :unsupported anomaly."
  stream/replay!)

(def ^{:stratum 0} subscribe!
  "Register a callback for events. 3-arg form subscribes to all events;
   4-arg form takes a filter-fn (fn [event] -> bool) so only matching
   events are delivered. Returns the subscriber-id passed in."
  stream/subscribe!)

(def ^{:stratum 0} unsubscribe!
  "Remove a subscriber (and its filter) by id. Returns nil."
  stream/unsubscribe!)

(def ^{:stratum 0} get-events
  "Query the in-memory event log. Returns a vector of event maps.
   Optional opts map filters/pages: :workflow-id, :event-type, :offset,
   :limit. Current streams also support authoritative :scope [type UUID] and
   return anomalies for invalid query options."
  stream/get-events)

(def ^{:stratum 0} get-latest-status
  "Return the most recent :agent/status event map for a workflow (and
   optionally a specific agent-id), or nil when none exist."
  stream/get-latest-status)

;; BD-2b: canonical on-disk paths. Exposed so callers outside this
;; component (cli workflow runner, sub-3 cleanup) agree with the file
;; sink on where a workflow's events + manifest live.
(def ^{:stratum 0} workflow-dir
  "Return the per-workflow events directory as a java.io.File. As of
   BD-2b sub-3b this is `{base-dir}/live/{workflow-id}/` (an alias for
   the live-workflow-dir). The file sink and the manifest module both
   reference this path so archival's live → archived rename moves them
   together. Arities: (workflow-id) defaults base-dir to
   ~/.miniforge/events; (base-dir workflow-id)."
  file/workflow-dir)

(def ^{:stratum 0} retention-hold
  "Multimethod `(retention-hold hold-key workflow-id events-dir)`: register
   a method under your own hold key to keep a workflow's archived events
   past their TTL while your store still needs them (the event cleanup
   asks every registered hold). Workflow id is the events directory name;
   events-dir is the events root being cleaned."
  cleanup/retention-hold)

(def ^{:stratum 0} cleanup-stale-events!
  "`(cleanup-stale-events! {:events-dir dir :ttl-ms ms})`: run the event
   retention pass now, as the file sink does in the background when it is
   created (which runs are archived or pruned: see the sinks namespace).
   Returns the number of files removed."
  cleanup/cleanup-stale-events!)

(def ^{:stratum 0} default-events-dir
  "The default events root (`~/.miniforge/events`) as a java.io.File —
   the base every other path fn in this family defaults to. Exposed so
   callers that must resolve the root themselves (the operator
   application layer reconstructing a resume context) read the same
   convention the file sink writes under instead of rebuilding it."
  sinks/default-events-dir)

(def ^{:stratum 0} operator-dir
  "The cross-workflow operator events directory (`{base-dir}/operator/`).
   Writer side: [[operator-event-file-path]] via the file sink; read
   side: the operator-event consumer (Phase D D-2). Arities: () defaults
   base-dir to ~/.miniforge/events; (base-dir)."
  sinks/operator-dir)

(def ^{:stratum 0} live-dir
  "`{base-dir}/live/`, one directory per in-flight workflow. Arities:
   () for ~/.miniforge/events; (base-dir)."
  sinks/live-dir)

(def ^{:stratum 0} archived-dir
  "`{base-dir}/archived/`, where the archive moves a terminal workflow's
   directory. Arities: () for ~/.miniforge/events; (base-dir)."
  sinks/archived-dir)

(def ^{:stratum 0} event-file-ms
  "`(event-file-ms file-name)`: the epoch ms an event file name records,
   in any grammar the sink has used; nil for any other name."
  naming/event-file-ms)

(def ^{:stratum 0} manifest-filename
  "The per-workflow manifest's file name. The manifest sits beside the
   event files in a workflow's events directory but is not an event."
  cleanup/manifest-filename)

(def ^{:stratum 0} serialize-event
  "Serialize an event map to the canonical Transit-JSON wire string —
   the exact encoding the file sink writes to disk (verbose mode: no
   cache codes; UUIDs/instants as `~u...`/`~t...` tag-strings the Rust
   consumer strips directly). Exposed for contract tooling: the
   supervisory golden-fixture generator serializes through this fn so
   vendored fixtures cannot drift from the production byte path.
   Pure: no IO."
  sinks/event->transit-json)

(def ^{:stratum 0} digest-content
  "Produce a bounded, reproducible digest map from arbitrary content
   (string, byte array, or any value coerced via str). Returns
   {:digest/preview (Unicode-safe UTF-8 prefix capped at
   max-preview-bytes), :digest/sha256 (lowercase hex SHA-256),
   :digest/original-size (UTF-8 byte length)}. Pure: no IO."
  digest/digest-content)

;; BD-2a shutdown-ordering primitives.
(def ^{:stratum 0} quiesce!
  "Fence future publishes for a workflow (when :workflow-id is given)
   and wait for in-flight publishes to settle. After return, publish!
   for that workflow returns a rejection map. Without :workflow-id, adds
   no fence and only waits for in-flight publishes. Returns a map:
   {:ok? true :pending-publishers 0} or {:ok? false :reason :timeout
   :pending-publishers N}. Opts: :workflow-id, :timeout-ms (default
   5000). Unsupported on current-profile streams."
  stream/quiesce!)

(def ^{:stratum 0} drain!
  "Wait for every event published before this call to reach all sinks,
   including each sink's optional drain hook. Returns a map: {:ok? true
   :drained-count N}, {:ok? false :reason :timeout :pending-count N}, or
   {:ok? false :reason :sink-error :failed-sinks [...]}. Opts:
   :timeout-ms (default 5000) is the total budget across in-flight
   settle plus sink drain. Unsupported on current-profile streams."
  stream/drain!)

;; Phase heartbeat scheduler — start/stop liveness signalling for long-running phases.
(def ^{:stratum 0} start-heartbeat!
  "Start profile-aware phase heartbeats; return an owned stop handle or anomaly.
   Current opts: positive :interval-ms (default 30s), :progress-sources (default
   :unknown). Declare sources only when substantive-work ports are instrumented
   continuously from entry. Every start creates a fresh activation; no replay
   inference. Legacy construction and invalid-interval exceptions are retained."
  heartbeat/start-heartbeat!)

(def ^{:stratum 0} stop-heartbeat!
  "Stop an owned scheduler. Nil-safe. Current handles close admission and cancel
   before waiting for an in-flight tick; successful stop leaves no running tick.
   Optional :may-interrupt? defaults false. Returns nil or a current anomaly."
  heartbeat/stop-heartbeat!)

(def ^{:stratum 0} observe-heartbeat-progress!
  "Report substantive progress through a captured current activation handle.
   Source must be declared at entry; position is positive, strictly increasing
   per source and activation. Repeats, stale positions and stopped handles cannot
   advance progress. Unknown coverage remains unknown. Returns nil or anomaly."
  heartbeat/observe-heartbeat-progress!)

(def ^{:stratum 0} heartbeat-dropped-count
  "Return the current activation's failed ephemeral publication count or anomaly."
  heartbeat/heartbeat-dropped-count)

;; ────────────────────────────────────────────────────────────────────────────
;; Event constructors
(def ^{:stratum 0} experiment-planned
  "Construct an N3 :opsv.experiment/planned event."
  opsv/experiment-planned)

(def ^{:stratum 0} experiment-started
  "Construct an N3 :opsv.experiment/started event."
  opsv/experiment-started)

(def ^{:stratum 0} load-step
  "Construct an N3 :opsv/load-step event."
  opsv/load-step)

(def ^{:stratum 0} guardrail-abort
  "Construct an N3 :opsv.guardrail/abort event."
  opsv/guardrail-abort)

(def ^{:stratum 0} convergence-iteration
  "Construct an N3 :opsv.convergence/iteration event."
  opsv/convergence-iteration)

(def ^{:stratum 0} policy-proposed
  "Construct an N3 :opsv.policy/proposed event."
  opsv/policy-proposed)

(def ^{:stratum 0} verification-result
  "Construct an N3 :opsv.verification/result event."
  opsv/verification-result)

(def ^{:stratum 0} actuation-emitted
  "Construct an N3 :opsv.actuation/emitted event."
  opsv/actuation-emitted)

(def ^{:stratum 0} drift-detected
  "Construct an N3 :opsv.drift/detected event."
  opsv/drift-detected)

(def ^{:stratum 0} actuation-disposition
  "Construct an N3 governed OPSV effect disposition event."
  opsv/actuation-disposition)

(def ^{:stratum 0} CheckpointLocation
  "Paired nonempty root/run-directory strings; producers supply validated canonical paths."
  recovery-location/Location)

(def ^{:stratum 0} checkpoint-location
  "Construct paired canonical root and physical run-directory metadata from validated paths; no I/O."
  events/checkpoint-location)

(def ^{:stratum 0} checkpoint-written
  "Construct a checkpoint write fact: stream, workflow UUID, phase, path, byte size,
   optional location record (1.1.0) or legacy root string (1.0.0)."
  events/checkpoint-written)

(def ^{:stratum 0} checkpoint-write-failed
  "Construct a failed write fact: stream, workflow UUID, phase, error-message/class map."
  events/checkpoint-write-failed)

(def ^{:stratum 0} machine-snapshot-written
  "Construct a snapshot write fact: stream, workflow UUID, state, path, byte size,
   optional location record (1.1.0) or legacy root string (1.0.0)."
  events/machine-snapshot-written)

(def ^{:stratum 0} machine-snapshot-write-failed
  "Construct a failed snapshot fact: stream, workflow UUID, state, error-message/class map."
  events/machine-snapshot-write-failed)

(def ^{:stratum 0} workflow-resumed
  "Construct a resume fact: stream, original workflow UUID, state, phase, skipped phases."
  events/workflow-resumed)

(def ^{:stratum 0} workflow-spec-hash-mismatch
  "Construct a drift fact: stream, workflow UUID, expected hash, actual hash."
  events/workflow-spec-hash-mismatch)

(def ^{:stratum 0} workflow-started
  "Build and return a :workflow/started event envelope map. Multi-arity
   for the legacy 2/3-arg call shape; the opts arity may carry
   :routing/trigger-event-id so the automation-edge-correlator links the
   handler workflow back to its routing trigger. Current drafts require
   :workflow/intent in opts and do not reserve a sequence number."
  events/workflow-started)

(def ^{:stratum 0} phase-started
  "Build and return a :workflow/phase-started event envelope map for the
   given phase keyword; optional context is attached as :phase/context.
   Current drafts require a fifth options argument with :phase/expected-agent."
  events/phase-started)

(def ^{:stratum 0} phase-completed
  "Build and return a :workflow/phase-completed event envelope map.
   Records :phase/outcome (legacy default :success) and, when present on the
   result, duration, artifacts, error, transition-request, redirect-to,
   tokens, cost, meta, and termination-reason. Current drafts require explicit
   outcome, duration and artifacts; construction does not reserve a position."
  events/phase-completed)

(def ^{:stratum 0} workspace-persisted
  "Build and return a :workspace/persisted event envelope map recording
   that a phase's worktree was archived to a checkpoint (phase, env-id,
   branch, commit-sha, bundle-path, persist-tier)."
  events/workspace-persisted)

(def ^{:stratum 0} agent-chunk
  "Build and return an :agent/chunk event envelope map carrying a
   streamed text delta for an agent; sets :chunk/done? when the optional
   done? flag is truthy."
  events/agent-chunk)

(def ^{:stratum 0} agent-status
  "Build and return an :agent/status event envelope map carrying a
   status-type keyword and human message for an agent."
  events/agent-status)

(def ^{:stratum 0} agent-tool-call
  "Build and return an :agent/tool-call event envelope map carrying the
   tool name(s) an agent invoked (:tool/name, :tool/names, :tool/call-id,
   :tool/args-preview). Legacy event kept for existing consumers."
  events/agent-tool-call)

(def ^{:stratum 0} agent-tool-call-started
  "Build and return an :agent/tool-call-started event envelope map
   marking the start of a tool call (:tool/name, :tool/names,
   :tool/args-digest, :tool/call-id); opens the latency span closed by
   tool-call-completed."
  events/agent-tool-call-started)

(def ^{:stratum 0} tool-call-completed
  "Build and return a :tool/call-completed event envelope map closing
   the latency span opened by agent-tool-call-started (:tool/call-id,
   :tool/result-digest, :tool/duration-ms, :tool/success?, :tool/error)."
  events/tool-call-completed)

(def ^{:stratum 0} phase-heartbeat
  "Build a heartbeat without publishing. Current streams require N3 §3.1.1
   liveness and explicit progress coverage; legacy streams retain tick fields.
   Current drafts acquire their journal sequence only on publication."
  events/phase-heartbeat)

(def ^{:stratum 0} workflow-completed
  "Build and return a :workflow/completed event envelope map carrying a
   status keyword and optional duration plus opts (tokens, cost,
   pr-info, pr-infos, evidence-bundle-id). Current drafts require :completed status,
   duration and evidence identity, and carry no competing status field."
  events/workflow-completed)

(def ^{:stratum 0} workflow-failed
  "Build and return a :workflow/failed event envelope map. Normalizes
   the error (Throwable, anomaly map, or plain map) into
   :workflow/failure-reason, :workflow/error-details,
   :workflow/anomaly-code and :workflow/retryable?. With :failure/class,
   opts may supply :failure/attribution. Invalid attribution is omitted.
   Current drafts require the class and may carry :workflow/failure-phase."
  events/workflow-failed)

(def ^{:stratum 0} valid-cancellation?
  "True for a cancel record :workflow/cancelled accepts: a non-blank
   requester, a source N3 names, and an action id for a :control-action
   source."
  events/valid-cancellation?)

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
  events/workflow-cancelled)

(def ^{:stratum 0} llm-request
  "Build and return an :llm/request event envelope map for an LLM call
   (model, optional prompt-tokens); assigns a fresh :llm/request-id."
  events/llm-request)

(def ^{:stratum 0} llm-response
  "Build and return an :llm/response event envelope map for an LLM
   response correlated by request-id; optional metrics add
   completion/total tokens, duration, and cost."
  events/llm-response)

(def ^{:stratum 0} agent-started
  "Build and return an :agent/started event envelope map; optional
   context is attached as :agent/context."
  events/agent-started)

(def ^{:stratum 0} agent-completed
  "Build and return an :agent/completed event envelope map; optional
   result is attached as :agent/result."
  events/agent-completed)

(def ^{:stratum 0} agent-failed
  "Build and return an :agent/failed event envelope map; optional error
   becomes :agent/error and optional :failure/class is carried through."
  events/agent-failed)

(def ^{:stratum 0} gate-started
  "Build and return a :gate/started event envelope map; optional
   artifact-summary is attached as :gate/artifact-summary."
  events/gate-started)

(def ^{:stratum 0} gate-passed
  "Build and return a :gate/passed event envelope map; optional
   duration-ms is attached as :gate/duration-ms."
  events/gate-passed)

(def ^{:stratum 0} gate-failed
  "Build and return a :gate/failed event envelope map; optional
   violations become :gate/violations and optional :failure/class is
   carried through."
  events/gate-failed)

(def ^{:stratum 0} phase-decision
  "Carry the exact runtime DecisionEnvelope. Current streams receive a draft;
   legacy streams retain constructor-assigned positions. Retain drafts for retries."
  events/phase-decision)

(def ^{:stratum 0} gate-rule-applied
  "Build and return a :gate/rule-applied event envelope map: per-rule
   policy evidence recording rule-id evaluated in phase with status
   (:passed, :failed, :skipped-by-phase, :not-applicable, :guidance). Optional
   extra carries :severity, :enforcement, and a NON-SENSITIVE
   :violation summary. Current streams receive sequence-free drafts."
  events/gate-rule-applied)

(def ^{:stratum 0} tool-invoked
  "Build and return a :tool/invoked event envelope map for a tool an
   agent invoked; optional params-summary is attached as
   :tool/params-summary."
  events/tool-invoked)

(def ^{:stratum 0} tool-completed
  "Build and return a :tool/completed event envelope map; optional
   result-summary is attached as :tool/result-summary."
  events/tool-completed)

(def ^{:stratum 0} milestone-reached
  "Build and return a :workflow/milestone-reached event envelope map for
   a milestone-id; optional description overrides the default message."
  events/milestone-reached)

(def ^{:stratum 0} milestone-started
  "Build and return a :phase/milestone-started event envelope map for a
   milestone-id; optional description overrides the default message."
  events/milestone-started)

(def ^{:stratum 0} milestone-completed
  "Build and return a :phase/milestone-completed event envelope map for
   a milestone-id; optional description overrides the default message."
  events/milestone-completed)

(def ^{:stratum 0} milestone-failed
  "Build and return a :phase/milestone-failed event envelope map for a
   milestone-id; optional reason overrides the default message."
  events/milestone-failed)

(def ^{:stratum 0} task-state-changed
  "Build and return a :task/state-changed event envelope map recording a
   DAG task transitioning from-state to-state (:dag/id, :task/id,
   :task/from-state, :task/to-state); optional context as :task/context."
  events/task-state-changed)

(def ^{:stratum 0} task-frontier-entered
  "Build and return a :task/frontier-entered event envelope map for a
   DAG task entering the ready frontier; optional frontier-size as
   :task/frontier-size."
  events/task-frontier-entered)

(def ^{:stratum 0} task-skip-propagated
  "Build and return a :task/skip-propagated event envelope map for a DAG
   task skipped by upstream propagation; optional cause-task as
   :task/cause-task."
  events/task-skip-propagated)

(def ^{:stratum 0} inter-agent-message-sent
  "Build and return an :agent/message-sent event envelope map for a
   message from one agent to another (:from-agent/id, :to-agent/id);
   optional message-type as :message/type."
  events/inter-agent-message-sent)

(def ^{:stratum 0} inter-agent-message-received
  "Build and return an :agent/message-received event envelope map for a
   message received by an agent (:from-agent/id, :to-agent/id); optional
   message-type as :message/type."
  events/inter-agent-message-received)

(def ^{:stratum 0} listener-attached
  "Build and return a :listener/attached event envelope map for a
   listener id; optional listener-type and capability as :listener/type
   / :listener/capability."
  events/listener-attached)

(def ^{:stratum 0} listener-detached
  "Build and return a :listener/detached event envelope map for a
   listener id; optional reason as :listener/reason."
  events/listener-detached)

(def ^{:stratum 0} annotation-created
  "Build and return an :annotation/created event envelope map for an
   advisory annotation from a listener (:listener/id,
   :annotation/type); optional content as :annotation/content."
  events/annotation-created)

(def ^{:stratum 0} control-action-requested
  "Build and return a :control-action/requested event envelope map
   (:action/id, :action/type); optional requester as :action/requester."
  events/control-action-requested)

(def ^{:stratum 0} control-action-executed
  "Build and return a :control-action/executed event envelope map for an
   action id; optional result as :action/result."
  events/control-action-executed)

(def ^{:stratum 0} create-chain-event-draft
  "Args: [stream event-type payload & [opts]]. Validate a v2 chain payload before
   allocating event identity. Supply run/definition identity and type-specific fields.
   No sequence or admission occurs; do not pass to the legacy publisher."
  events/create-chain-event-draft)

(def ^{:stratum 0} chain-started
  "Build and return a :chain/started event envelope map (chains are not
   workflow-scoped, so :workflow/id is nil) carrying :chain/id and
   :chain/step-count."
  events/chain-started)

(def ^{:stratum 0} chain-step-started
  "Build and return a :chain/step-started event envelope map carrying
   :chain/id, :step/id, :step/index, and :step/workflow-id.
   Optional final opts accept :workflow/id for child identity and legacy sequencing."
  events/chain-step-started)

(def ^{:stratum 0} chain-step-completed
  "Build and return a :chain/step-completed event envelope map carrying
   :chain/id, :step/id, and :step/index.
   Optional final opts accept :workflow/id for child identity and legacy sequencing."
  events/chain-step-completed)

(def ^{:stratum 0} chain-step-failed
  "Build and return a :chain/step-failed event envelope map carrying
   :chain/id, :step/id, :step/index, and :chain/error; optional
   :failure/class and :workflow/id in the final options map."
  events/chain-step-failed)

(def ^{:stratum 0} chain-completed
  "Build and return a :chain/completed event envelope map carrying
   :chain/id, :chain/duration-ms, and :chain/step-count."
  events/chain-completed)

(def ^{:stratum 0} chain-failed
  "Build and return a :chain/failed event envelope map carrying
   :chain/id, :chain/failed-step, and :chain/error; optional
   :failure/class."
  events/chain-failed)

;; OCI container events
(def ^{:stratum 0} container-started
  "Build and return an :oci/container-started event envelope map for a
   container id; optional opts add :oci/image-digest and
   :oci/trust-level."
  events/container-started)

(def ^{:stratum 0} container-completed
  "Build and return an :oci/container-completed event envelope map
   carrying :oci/container-id and :oci/exit-code; optional duration-ms
   as :oci/duration-ms."
  events/container-completed)

;; Capsule egress events (N11-delta-2 §5.8.2)
(def ^{:stratum 0} capsule-open-egress
  "Build and return a :capsule/open-egress event envelope map naming, as
   :capsule/id, a governed capsule that may reach any host, with
   :egress/status :open (it reports open egress) or :unconfirmed (it
   reports none)."
  events/capsule-open-egress)

;; Tool supervision events
(def ^{:stratum 0} tool-use-evaluated
  "Build and return a :supervision/tool-use-evaluated event envelope map
   capturing a supervisor's decision on a tool-use request (:tool/name,
   :supervision/decision); optional opts add :supervision/reasoning,
   :supervision/meta-eval?, :supervision/confidence, :workflow/phase."
  events/tool-use-evaluated)

;; Meta-loop supervision events
(def ^{:stratum 0} meta-loop-halt-requested
  "Build and return a :meta-loop/halt-requested event envelope map recording a
   meta-agent's REFUSE: :halt/halting-agent and :halt/reason-code (RefusalReason);
   optional opts add :halt/detail and :workflow/phase."
  events/meta-loop-halt-requested)

;; Control plane events
(def ^{:stratum 0} cp-agent-registered
  "Build and return a :control-plane/agent-registered event envelope map
   for an external agent registering with the control plane (:cp/agent-id,
   :cp/vendor); optional opts add name, external-id, capabilities,
   metadata, tags, heartbeat-interval-ms."
  events/cp-agent-registered)

(def ^{:stratum 0} cp-agent-heartbeat
  "Build and return a :control-plane/agent-heartbeat event envelope map
   (:cp/agent-id, :cp/status); optional opts add :cp/task and
   :cp/metrics."
  events/cp-agent-heartbeat)

(def ^{:stratum 0} cp-agent-state-changed
  "Build and return a :control-plane/agent-state-changed event envelope
   map recording an agent's normalized state transition (:cp/agent-id,
   :cp/from-status, :cp/to-status)."
  events/cp-agent-state-changed)

(def ^{:stratum 0} cp-decision-created
  "Build and return a :control-plane/decision-created event envelope map
   for an agent's decision request (:cp/agent-id, :cp/decision-id,
   :cp/summary); optional priority-or-opts add priority, type, context,
   options, deadline."
  events/cp-decision-created)

(def ^{:stratum 0} cp-decision-resolved
  "Build and return a :control-plane/decision-resolved event envelope
   map for a human-resolved decision (:cp/decision-id, :cp/resolution);
   optional comment as :cp/comment."
  events/cp-decision-resolved)

(def ^{:stratum 0} intervention-requested
  "Build and return a :supervisory/intervention-requested event envelope
   map, merging the intervention map into the envelope."
  events/intervention-requested)

(def ^{:stratum 0} intervention-state-changed
  "Build and return a :supervisory/intervention-state-changed event
   envelope map for an InterventionRequest lifecycle change
   (:intervention/id, :intervention/state); optional opts carry the
   many :intervention/* detail fields (from-state, type, target-type,
   target-id, requested-by, justification, outcome, ...)."
  events/intervention-state-changed)

(def ^{:stratum 0} intervention-request-event
  "Build the :supervisory/intervention-requested event an operator
   surface writes into the operator directory, or an :invalid-input
   anomaly when a required field is missing. Required:
   :intervention/type, :intervention/target-type, :intervention/target-id,
   :intervention/requested-by, :intervention/request-source. Pure."
  operator-requests/intervention-request-event)

(def ^{:stratum 0} request-intervention!
  "Write an intervention request atomically into
   `{events-dir}/operator/` for the operator-event consumer (Phase D
   decision 1 — the one control channel). Takes the keys of
   [[intervention-request-event]] plus optional :events-dir. Returns the
   written event (with :source/file) or an :invalid-input anomaly."
  operator-requests/request-intervention!)

;; PR scoring (N5-delta-2 §4.1)
(def ^{:stratum 0} pr-created
  "Build and return a :pr/created event envelope map for a
   workflow-owned PR (:pr/repo, :pr/number, :pr/url, :pr/branch);
   optional title, author, merge-order. Lets consumers attach a PR to
   its owning workflow run."
  events/pr-created)

(def ^{:stratum 0} pr-scored
  "Build and return a :pr/scored event envelope map carrying PR scoring
   results (:pr/readiness, :pr/risk, :pr/policy, :pr/recommendation —
   any subset). Not inherently workflow-scoped; opts :workflow/id scopes
   it to a run."
  events/pr-scored)

;; Routing trigger events (N5-delta-4 §4.2)
(def ^{:stratum 0} pr-monitor-review-comments-arrived
  "Build and return a :pr-monitor/review-comments-arrived event envelope
   map (:workflow/id nil — PR-scoped) for new review comments on an owned
   PR (:pr/repo, :pr/number, :comments/count); optional agent-session-id
   as :comments/agent-session-id."
  events/pr-monitor-review-comments-arrived)

(def ^{:stratum 0} pr-monitor-ci-failed
  "Build and return a :pr-monitor/ci-failed event envelope map
   (:workflow/id nil) for a CI status reaching a non-success terminal
   state on an owned PR (:pr/repo, :pr/number, :ci/check-name,
   :ci/conclusion). :ci/conclusion is an open keyword."
  events/pr-monitor-ci-failed)

(def ^{:stratum 0} standards-review-posted
  "Build and return a :standards-review/posted event envelope map
   (:workflow/id nil) for a standards-review comment on a PR (:pr/repo,
   :pr/number, :review/severity). :review/severity is an open keyword;
   optional affected-workflow-run-id as :affected/workflow-run-id."
  events/standards-review-posted)

;; Zettelkasten lifecycle (miniforge-fleet Phase E.3)
(def ^{:stratum 0} zettel-promoted
  "Build and return a :zettel/promoted event envelope map emitted when a
   zettel revision transitions to :trusted and becomes eligible to ride
   the Fleet event log. Carries the zettel's revision-keyed identity and
   content; Fleet-share intent (:fleet/shareable, :fleet/share-scope,
   :privacy/classification) rides through from the zettel when present.
   Args: stream, workflow-id, zettel map, oss-version; optional opts
   carry envelope identity (:org/id, :workspace/id, :repo/id,
   :auth/context)."
  events/zettel-promoted)

;; ────────────────────────────────────────────────────────────────────────────
;; Listener, control, approval, and callback APIs
(def ^{:stratum 0} register-listener!
  "Register a listener on the stream with a capability level (:observe,
   :advise, or :control), wrapping its callback with capability-based
   and user filters and emitting :listener/attached. Returns the new
   listener-id (UUID). Throws an :anomalies/incorrect anomaly when the
   capability is invalid. listener-spec keys: :listener/type,
   :listener/capability, :listener/identity, :listener/filters,
   :listener/callback, :listener/options."
  listeners/register-listener!)

(def ^{:stratum 0} deregister-listener!
  "Unsubscribe a listener by id, drop its metadata, and emit
   :listener/detached. Returns true when the listener existed, or nil
   when no listener matched the id."
  listeners/deregister-listener!)

(def ^{:stratum 0} list-listeners
  "Return a sequence of registered listener metadata maps for the
   stream (empty when none registered)."
  listeners/list-listeners)

(def ^{:stratum 0} submit-annotation!
  "Submit an advisory annotation from a listener; requires :advise or
   :control capability. Emits and returns the :annotation/created event
   map. Throws an :anomalies/not-found anomaly when the listener is
   unknown, or :anomalies/forbidden when its capability is
   insufficient. annotation keys: :annotation/type, :annotation/content,
   :annotation/workflow-id."
  listeners/submit-annotation!)

(def ^{:stratum 0} create-control-action
  "Build a structured control-action map from an action-type keyword
   (:pause, :resume, :retry, :rollback, :cancel, :quarantine,
   :adjust-budget, :emergency-stop, :gate-override, ...), a target map
   ({:target-type :workflow|:agent|:fleet :target-id ...}), and a
   requester map ({:principal :role :listener-id}). Returns a map with
   :action/id, :action/type, :action/target, :action/requester,
   :action/status :pending, :action/created-at, plus optional
   :action/justification and :action/parameters."
  control/create-control-action)

(def ^{:stratum 0} default-roles
  "Default RBAC role definitions for structured control actions."
  control/default-roles)

(def ^{:stratum 0} authorize-action
  "Check RBAC authorization for a control action against role
   definitions. Returns {:authorized? true :reason string} when the
   role permits the action on the target category, else {:authorized?
   false :reason string :anomaly map} (unknown role / unknown target
   type / forbidden action)."
  control/authorize-action)

(def ^{:stratum 0} execute-control-action!
  "Authorize then execute a control action. Emits
   :control-action/requested before and :control-action/executed after.
   On RBAC denial returns {:status :denied :reason string :anomaly map}
   and runs no execution-fn. On authorization, runs execution-fn and
   preserves structured success/failure results. Anomalies and thrown exceptions
   become response/failure; only unstructured values use response/success."
  control/execute-control-action!)

(def ^{:stratum 0} requires-approval?
  "Return true when the given action-type keyword requires multi-party
   approval (:gate-override or :budget-escalation), else false."
  control/requires-approval?)

(def ^{:stratum 0} execute-control-action-with-approval!
  "Execute a control action, gating on approval first. When the action
   type requires approval, creates an approval request, emits
   :approval/requested, and returns {:status :awaiting-approval
   :approval/id ... :approval/required-signers ... :approval/quorum
   ...}. Otherwise delegates to execute-control-action! and returns its
   result map. approval-opts: :required-signers, :quorum,
   :approval-manager."
  control/execute-control-action-with-approval!)

(def ^{:stratum 0} approval-succeeded?
  "Return true when a builder response (from response/success)
   succeeded, else false. Use to test submit-approval / cancel-approval
   results."
  approval/approval-succeeded?)

(def ^{:stratum 0} approval-failed?
  "Return true when a builder response (from response/failure) failed,
   else false. Use to test submit-approval / cancel-approval results."
  approval/approval-failed?)

(def ^{:stratum 0} create-approval-request
  "Create a new approval-request map requiring quorum-based signing.
   Args: action-id (UUID), required-signers (vector of strings), quorum
   (count), and optional opts (:expires-in-hours default 24,
   :metadata). Returns a map with :approval/id, :approval/action-id,
   :approval/status :pending, :approval/required-signers,
   :approval/quorum, :approval/signatures [], :approval/created-at,
   :approval/expires-at, plus :approval/metadata when supplied."
  approval/create-approval-request)

(def ^{:stratum 0} submit-approval
  "Submit an :approve or :reject decision from a signer for an approval
   request. On success returns a builder success wrapping the updated
   request (status transitions to :approved on quorum, :rejected
   immediately on any reject, else stays :pending). Returns a builder
   failure (anomaly) when not pending, expired, signer unauthorized,
   already signed, or the decision is invalid. Optional opts: :reason."
  approval/submit-approval)

(def ^{:stratum 0} check-approval-status
  "Return the effective status keyword of an approval request, mapping
   a pending-but-expired request to :expired. One of :pending,
   :approved, :rejected, :expired, or :cancelled."
  approval/check-approval-status)

(def ^{:stratum 0} cancel-approval
  "Cancel a pending approval request, recording canceller and reason.
   Returns a builder success wrapping the updated request (status
   :cancelled), or a builder failure when the request is not pending."
  approval/cancel-approval)

(def ^{:stratum 0} create-approval-manager
  "Create an atom-backed approval manager. Returns an atom holding
   {:approvals {}} keyed by approval id."
  approval/create-approval-manager)

(def ^{:stratum 0} store-approval!
  "Store an approval request in the manager atom under its :approval/id.
   Returns the stored approval map."
  approval/store-approval!)

(def ^{:stratum 0} get-approval
  "Look up an approval request in the manager atom by id. Returns the
   approval map, or nil when absent."
  approval/get-approval)

(def ^{:stratum 0} update-approval!
  "Replace an approval request in the manager atom (keyed by its
   :approval/id). Returns the updated approval map."
  approval/update-approval!)

(def ^{:stratum 0} list-approvals
  "List approval requests held by the manager atom. Returns a vector of
   approval maps. Optional opts :status filters by effective status
   (via check-approval-status)."
  approval/list-approvals)

(def ^{:stratum 0} create-streaming-callback
  "Callback invoked by the LLM client for each parsed stream event.
   Returns a stateful callback fn of one parsed-event map. On tool-use
   events emits both :agent/tool-call (legacy) and
   :agent/tool-call-started (opens a latency span, digesting
   tool-args-preview via digest-content); on tool-result events emits
   :tool/call-completed closing that span with :tool/duration-ms and a
   digested :tool/result-digest; on heartbeat does nothing; otherwise
   emits :agent/chunk for the text delta. Args: stream-atom,
   workflow-id, agent-id, optional opts (:print?, :quiet?)."
  callbacks/create-streaming-callback)

;; ────────────────────────────────────────────────────────────────────────────
;; Reliability metric event constructors (N3 §3.17)
(def ^{:stratum 0} sli-computed
  "Build and return a :reliability/sli-computed event envelope map
   (:workflow/id nil) for an SLI value computed over a rolling window
   (:sli/name, :sli/value, :sli/window); optional opts add :sli/tier and
   :sli/dimensions."
  events/sli-computed)

(def ^{:stratum 0} slo-breach
  "Build and return a :reliability/slo-breach event envelope map
   (:workflow/id nil) for a missed SLO target (:slo/sli-name,
   :slo/target, :slo/actual, :slo/tier, :slo/window)."
  events/slo-breach)

(def ^{:stratum 0} error-budget-update
  "Build and return a :reliability/error-budget-update event envelope
   map (:workflow/id nil) for recomputed error budget state
   (:budget/tier, :budget/sli, :budget/remaining, :budget/burn-rate,
   :budget/window)."
  events/error-budget-update)

(def ^{:stratum 0} dependency-health-updated
  "Build and return a :dependency/health-updated event envelope map
   (:workflow/id nil) for a changed dependency health projection,
   merging the dependency map; optional previous-status as
   :dependency/previous-status."
  events/dependency-health-updated)

(def ^{:stratum 0} dependency-recovered
  "Build and return a :dependency/recovered event envelope map
   (:workflow/id nil) for a dependency returning to healthy, merging the
   dependency map; optional previous-status as
   :dependency/previous-status."
  events/dependency-recovered)

(def ^{:stratum 0} degradation-mode-changed
  "Build and return a :reliability/degradation-mode-changed event
   envelope map (:workflow/id nil) for a degradation-mode transition
   (:degradation/from, :degradation/to, :degradation/trigger)."
  events/degradation-mode-changed)

(def ^{:stratum 0} safe-mode-entered
  "Build and return a :safe-mode/entered event envelope map (:workflow/id
   nil) recording safe-mode activation (:safe-mode/trigger); optional
   details as :safe-mode/trigger-details."
  events/safe-mode-entered)

(def ^{:stratum 0} safe-mode-exited
  "Build and return a :safe-mode/exited event envelope map (:workflow/id
   nil) recording safe-mode deactivation (:safe-mode/exited-by,
   :safe-mode/justification, :safe-mode/duration-ms,
   :safe-mode/workflows-queued)."
  events/safe-mode-exited)

;; Repository intelligence event constructors (RN-19/20)
(def ^{:stratum 0} repo-index-quality-measured
  "Build and return a :repo-index/quality-measured event envelope map
   (:workflow/id nil) emitted by the index quality tracker (RN-19) when
   it samples the composite quality score for a named index
   (:index/id, :index/quality-score, :index/coverage, :index/staleness-ms);
   optional opts add :index/measured-at."
  events/repo-index-quality-measured)

(def ^{:stratum 0} repo-index-coverage-changed
  "Build and return a :repo-index/coverage-changed event envelope map
   (:workflow/id nil) emitted by the index quality tracker (RN-20) when
   coverage for a named index changes beyond the configured threshold
   (:index/id, :index/previous-coverage, :index/coverage); optional opts
   add :index/changed-files."
  events/repo-index-coverage-changed)

;; ────────────────────────────────────────────────────────────────────────────
;; Meta-loop event constructors
(def ^{:stratum 0} meta-loop-cycle-completed
  "Build and return a :meta-loop/cycle-completed event envelope map
   (:workflow/id nil), merging the summary map (signals, diagnoses,
   proposals counts)."
  events/meta-loop-cycle-completed)

(def ^{:stratum 0} meta-loop-cycle-failed
  "Build and return a :meta-loop/cycle-failed event envelope map
   (:workflow/id nil) for an unhandled meta-loop exception
   (:meta-loop/error, :meta-loop/error-class)."
  events/meta-loop-cycle-failed)

;; ────────────────────────────────────────────────────────────────────────────
;; Observer / knowledge failure event constructors
(def ^{:stratum 0} observer-signal-failed
  "Build and return an :observer/signal-failed event envelope map for a
   failure forwarding a signal to the meta-loop (:observer/error)."
  events/observer-signal-failed)

(def ^{:stratum 0} knowledge-synthesis-failed
  "Build and return a :knowledge/synthesis-failed event envelope map
   (:workflow/id nil) for a pattern-synthesis failure (:knowledge/error)."
  events/knowledge-synthesis-failed)

(def ^{:stratum 0} knowledge-promotion-failed
  "Build and return a :knowledge/promotion-failed event envelope map
   (:workflow/id nil) for a learning-promotion failure
   (:knowledge/error)."
  events/knowledge-promotion-failed)

;; Agent stream-stall and session events (GROUP 1+4, GROUP 2)
(def ^{:stratum 0} agent-stream-stalled
  "Build and return an :agent/stream-stalled event envelope map
   indicating the agent output stream has gone silent past the gap
   threshold (:workflow/phase, :stream/gap-duration-ms, :agent/backend).
   Consumed by the self-healing supervisor."
  events/agent-stream-stalled)

(def ^{:stratum 0} agent-session-captured
  "Build and return an :agent/session-captured event envelope map
   recording the backend session id from the initial handshake
   (:workflow/phase, :agent/backend, :agent/session-id). Must be emitted
   before the first tool call so resume-on-kill has a valid session id."
  events/agent-session-captured)

;; ────────────────────────────────────────────────────────────────────────────
;; Event-stream reader — replay events from the file-sink layout
(def ^{:stratum 0} strip-transit-prefix
  "Turn a raw transit-JSON parse back into idiomatic Clojure data,
   walking maps and vectors recursively: strings prefixed with `~:`
   become keywords; `~u` / `~t` (UUID / instant) prefixes become the
   stripped string form. Returns the de-prefixed value."
  reader/strip-transit-prefix)

(def ^{:stratum 0} read-event-file
  "Parse one transit-JSON event file into an event map (prefixes
   stripped: `:event/type` back to a keyword, UUID/instant values as
   plain strings). Returns the parsed map, or nil when the file cannot
   be read or parsed — callers that must be loud about malformed files
   branch on the nil themselves."
  reader/read-event-file)

(def ^{:stratum 0} read-workflow-events
  "Read every `.json` event file under a workflow directory, sorted by
   timestamp-prefixed filename, parsed as transit-JSON and de-prefixed.
   Arg `dir` is a java.io.File or String path. Returns a vector of
   parsed event maps, or nil when the directory does not exist.
   Unreadable files are skipped; their paths are in the vector's
   metadata under `:event-stream/unreadable-files`."
  reader/read-workflow-events)

(def ^{:stratum 0} stored-workflow-ids
  "Distinct workflow IDs under live, archived and legacy layouts; excludes operator storage."
  discovery/workflow-ids)

(def ^{:stratum 0} workflow-events-dir
  "`(workflow-events-dir base-dir workflow-id)`: the first existing of the
   archived → live → legacy directories of a workflow, or nil."
  reader/workflow-events-dir)

(def ^{:stratum 0} workflow-id-segment
  "`(workflow-id-segment workflow-id)`: the id as one filesystem-safe path
   segment; ids with separators or `..` map to a stable hashed name."
  naming/workflow-id-segment)

(def ^{:stratum 0} event-order-key
  "`(event-order-key event)`: [timestamp-ms sequence-number], the order to
   sort read events by before taking the newest; file names order them
   only to their recorded time."
  reader/event-order-key)

(def ^{:stratum 0} read-workflow-events-by-id
  "Read events for a workflow id under a base events dir, probing the
   archived → live → legacy layouts and reading the first that exists.
   Args: base-dir, workflow-id (UUID, keyword, or string). Returns a
   vector of parsed event maps, or nil when no layout contains the
   workflow. Unreadable files are skipped; their paths are in the
   vector's metadata under `:event-stream/unreadable-files`."
  reader/read-workflow-events-by-id)

(def ^{:stratum 0} canonical-workflow-id
  "Restore a canonical workflow UUID string. Preserve all other IDs."
  layout-reader/as-uuid)

(def ^{:stratum 0} read-layout-events
  "Read a workflow's typed file-sink events in tail order. Returns nil for
   an absent layout, [] for an empty, incomplete or foreign snapshot."
  layout-replay/read-events)

(def ^{:stratum 0} start-layout-tail!
  "`(start-layout-tail! events-dir on-event & [opts])`: follow the runs
   other processes write under `events-dir` (live/ and archived/
   workflow directories) on a daemon thread, calling `on-event` with each
   new event in creation order, with UUID ids. Runs active at start are
   read in full; older history is skipped. Opts: :poll-ms (500),
   :window-ms (600000, how recently a directory was written to count as
   active), :thread-name. Returns a function that stops it."
  layout-tail/start!)

(def ^{:stratum 0} read-layout-start-event
  "`(read-layout-start-event events-dir workflow-id)`: the run's
   :workflow/started event from its archived/ or live/ directory under
   `events-dir`, ids as UUIDs; nil when there is none."
  layout-reader/start-event)

;; ────────────────────────────────────────────────────────────────────────────
;; Event timeline renderer
(def ^{:stratum 0} render-timeline
  "Transform a seq of parsed event maps (as from read-workflow-events)
   into a human-readable multi-line timeline string, one line per event
   (HH:mm:ss  <phase>  <detail>) with inserted gap lines between events
   whose timestamp gap exceeds the threshold. Returns a string (empty
   string for empty/nil input). Pure: no IO. Arities: (events) uses a
   60s default gap; (events opts) takes {:gap-threshold-ms long}."
  timeline/render-timeline)
