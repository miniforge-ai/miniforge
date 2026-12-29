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
(ns ai.miniforge.phase.interface
  "Phase interceptor registry interface.

   Phases are interceptors with :enter, :leave, and :error functions.
   Each phase type registers via defmethod, providing defaults and behavior.

   Usage:
     (get-phase-interceptor {:phase :implement})
     (get-phase-interceptor {:phase :implement :budget {:tokens 50000}})

   Interceptor structure (Pedestal-style):
     {:name    keyword?
      :enter   (fn [ctx] -> ctx)    ; Execute phase
      :leave   (fn [ctx] -> ctx)    ; Post-processing
      :error   (fn [ctx ex] -> ctx) ; Error handling/repair}"
  (:require
   [ai.miniforge.phase.agent-behavior :as agent-behavior]
   ;; Load core terminal phase so `{:phase :done}` works in every runtime
   ;; that depends on the phase registry. The require is for side effects
   ;; (defmethod + register-phase-defaults!) — no symbols are referenced
   ;; from this namespace.
   [ai.miniforge.phase.done]
   [ai.miniforge.phase.file-context :as file-context]
   [ai.miniforge.phase.file-context-config :as file-context-config]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.phase.phase-result :as phase-result]
   [ai.miniforge.phase.registry :as registry]
   [ai.miniforge.phase.status :as status]
   [ai.miniforge.phase.telemetry :as telemetry]))

;------------------------------------------------------------------------------ Layer 0

;; Phase-result pass-throughs
(def ^{:stratum 0} enter-context
  "Build canonical phase result context."
  phase-result/enter-context)

(def ^{:stratum 0} exception-error
  "Build error map from exception."
  phase-result/exception-error)

;; Re-export registry functions
(defn ^{:stratum 0} ensure-phase-implementations-loaded!
  "Require the configured phase implementations that are on the classpath,
   once per process. Returns {:loaded [ns ...] :skipped [ns ...]}."
  []
  (loader/ensure-phase-implementations-loaded!))

(def ^{:stratum 0} configured-phase-namespaces
  "Return the configured phase implementation namespaces discovered from resources."
  loader/configured-phase-namespaces)

(def ^{:stratum 0} reset-phase-loader!
  "Reset phase implementation loader state for tests."
  loader/reset-loader!)

(def ^{:stratum 0} merge-with-defaults
  "Merge user config with phase defaults."
  registry/merge-with-defaults)

(def ^{:stratum 0} register-phase-defaults!
  "Register default configuration for a phase type."
  registry/register-phase-defaults!)

(def ^{:stratum 0} get-phase-interceptor-method
  "The raw multimethod for registering phase interceptor implementations.
   Use defmethod on this for new phase types."
  registry/get-phase-interceptor)

(def ^{:stratum 0} extract-status
  "Extract a status keyword from a map by trying known status keys."
  status/extract-status)

(def ^{:stratum 0} succeeded?
  "Check if a result map indicates success."
  status/succeeded?)

(def ^{:stratum 0} failed?
  "Check if a result map indicates failure."
  status/failed?)

(def ^{:stratum 0} already-done?
  "Check if a result map indicates work was already complete (neutral outcome)."
  status/already-done?)

(def ^{:stratum 0} succeeded-or-done?
  "Check if a result map indicates success or already-done (neutral)."
  status/succeeded-or-done?)

(def ^{:stratum 0} retrying?
  "Check if a result map indicates retry."
  status/retrying?)

(def ^{:stratum 0} transition-request
  "Return the transition request attached to a phase result, if any."
  phase-result/transition-request)

(def ^{:stratum 0} transition-target
  "Return the requested transition target phase, if any."
  phase-result/transition-target)

(def ^{:stratum 0} redirect-requested?
  "True when a phase result requests a redirect transition."
  phase-result/redirect-requested?)

(def ^{:stratum 0} blocked?
  "True when a phase result carries a refusal reason (a blocked outcome)."
  phase-result/blocked?)

(def ^{:stratum 0} blocked-reason
  "Return the RefusalReason keyword for a blocked phase result, if any."
  phase-result/blocked-reason)

(def ^{:stratum 0} outcome
  "Resolve a completed phase's typed act (:phase/outcome) from its result and
   a success verdict — the single derivation shared by the event stream and
   the views. See phase-result/outcome for the precedence rules."
  phase-result/outcome)

(def ^{:stratum 0} create-streaming-callback
  "Create a phase-scoped streaming callback when an event stream is available."
  telemetry/create-streaming-callback)

(def ^{:stratum 0} resolve-event-stream
  "Locate the event-stream atom from an execution context.
   Checks :event-stream and :execution/event-stream keys."
  telemetry/resolve-event-stream)

(def ^{:stratum 0} create-streaming-callback-or-noop
  "Create a phase-scoped streaming callback, or no-op if unavailable.
   Never returns nil — always returns a callable function."
  telemetry/create-streaming-callback-or-noop)

(def ^{:stratum 0} emit-agent-started!
  "Emit an :agent/started event when a phase begins agent execution."
  telemetry/emit-agent-started!)

(def ^{:stratum 0} emit-agent-completed!
  "Emit an :agent/completed event when a phase finishes agent execution."
  telemetry/emit-agent-completed!)

(def ^{:stratum 0} emit-milestone-started!
  "Emit a :phase/milestone-started event when a milestone checkpoint begins.
   Called from phase :enter functions."
  telemetry/emit-milestone-started!)

(def ^{:stratum 0} emit-milestone-completed!
  "Emit a :phase/milestone-completed event when a milestone checkpoint succeeds.
   Called from emit-phase-milestone! on :success outcome."
  telemetry/emit-milestone-completed!)

(def ^{:stratum 0} emit-milestone-failed!
  "Emit a :phase/milestone-failed event when a milestone checkpoint fails.
   Called from emit-phase-milestone! on non-:success outcome."
  telemetry/emit-milestone-failed!)

(def ^{:stratum 0} emit-phase-milestone!
  "Emit the milestone events for a finished phase: (emit-phase-milestone! ctx
   phase-kw result). An :outcome of :success in `result` emits
   :phase/milestone-completed then :workflow/milestone-reached; any other
   outcome emits :phase/milestone-failed, with `result`'s :error :message as
   the reason when present. Publishes no :workflow/phase-completed: the
   workflow runner publishes that from the phase's result. Safe no-op when
   event-stream is absent or publishing fails."
  telemetry/emit-phase-milestone!)

(def ^{:stratum 0} determine-phase-status
  "Resolve the outcome status for a phase from its result and gate outputs."
  status/determine-phase-status)

(def ^{:stratum 0} load-files-in-scope
  "Load file contents for a phase's configured in-scope paths."
  file-context/load-files-in-scope)

(def ^{:stratum 0} load-files-with
  "(load-files-with read-text files-in-scope opts): `load-files-in-scope`'s
   limits and shape, each path read with READ-TEXT, a function of the
   relative path returning its text or nil."
  file-context/load-files-with)

(def ^{:stratum 0} file-context-limits
  "The limits `load-files-in-scope` reads with by default:
   {:max-files :max-lines-per-file}, from `file-context-config/limits`."
  file-context-config/limits)

(def ^{:stratum 0} load-and-filter-behaviors
  "Load and filter rule-pack agent-behavior entries applicable to a phase.
   Full path (behavior + knowledge) — for enforcement-adjacent consumers."
  agent-behavior/load-and-filter-behaviors)

(def ^{:stratum 0} load-guidance-addendum
  "N13 guidance tier: compact, behavior-only, seed-restricted, capped addendum
   for authoring sessions (plan/implement). See agent-behavior namespace."
  agent-behavior/load-guidance-addendum)

(def ^{:stratum 0} success
  "Build a successful environment-model phase result."
  phase-result/success)

(def ^{:stratum 0} error
  "Build an error environment-model phase result."
  phase-result/error)

(def ^{:stratum 0} blocked
  "Build a blocked (refused) phase result tagged with a RefusalReason cause."
  phase-result/blocked)

(def ^{:stratum 0} skipped
  "Build a skipped-phase result for phases that short-circuit."
  phase-result/skipped)

(def ^{:stratum 0} fail-phase
  "Mark a phase state as failed and attach the error map."
  phase-result/fail-phase)

(def ^{:stratum 0} request-redirect
  "Attach a redirect transition request to a phase result."
  phase-result/request-redirect)

(def ^{:stratum 0} fail-and-request-redirect
  "Mark a phase state as failed and request a redirect transition."
  phase-result/fail-and-request-redirect)

(def ^{:stratum 0} test-metrics
  "Build a standard test-phase metrics map."
  phase-result/test-metrics)

(def ^{:stratum 0} result-succeeded?
  "True when a phase result map has :status :success.
   Distinct from `succeeded?` which inspects multiple status keys across
   execution/step/chain shapes."
  phase-result/succeeded?)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-phase-interceptor
  "Get interceptor for a phase configuration.

   Arguments:
     config - Map with :phase keyword and optional overrides
              {:phase :implement :budget {:tokens 50000}}

   Returns:
     Interceptor map with :name, :enter, :leave, :error"
  [config]
  (ensure-phase-implementations-loaded!)
  (registry/get-phase-interceptor config))

(defn ^{:stratum 1} list-phases
  "List all registered phase types.

   Returns:
     Set of phase keywords"
  []
  (ensure-phase-implementations-loaded!)
  (registry/list-phases))

(defn ^{:stratum 1} phase-defaults
  "Get default configuration for a phase type.

   Arguments:
     phase-kw - Phase keyword like :plan, :implement

   Returns:
     Default config map or nil if unknown"
  [phase-kw]
  (ensure-phase-implementations-loaded!)
  (registry/phase-defaults phase-kw))

(defn ^{:stratum 1} handle-error
  "Standard interceptor `:error` handler. Replaces the
   `(defn error-<phase> [ctx ex] …)` boilerplate that every
   phase-software-factory interceptor used to repeat verbatim:

       within iteration budget                         → retry
       past budget AND `:on-fail` set AND redirect?    → fail with verdict
       otherwise                                       → fail and propagate

   Phase 4b: when the phase-level retry budget is exhausted AND
   `redirect?` is true AND `:on-fail` is set, the handler attaches
   `:phase/verdict :repair-requested` to the phase result instead of
   calling `phase/fail-and-request-redirect`. The FSM's verdict-driven
   guarded `:phase/fail` array (Phase 2b/3) handles routing from there
   — single accounting site, same as the normal-flow path.

   Iteration count is read from `[:phase :iterations]`, the budget
   ceiling from `[:phase :budget :iterations]` (falling back to
   `default-budget` when not specified — that's the per-phase legacy
   default each interceptor used to hard-code), and the redirect target
   from `[:phase-config :on-fail]`. The error payload is constructed via
   `exception-error` (re-exported just above this defn).

   - `default-budget` defaults to 1; pass 0 to opt out of retries (the
     Observe phase fails on first error).
   - `redirect?` defaults to true (the original verify/implement/review
     behavior). Pass `false` to ignore `:on-fail` and always fail in
     place when the budget is exhausted — that's the historical behavior
     for the explore, plan, and observe interceptors, none of which ever
     read `:phase-config :on-fail`."
  ([ctx ex] (handle-error ctx ex 1 true))
  ([ctx ex default-budget] (handle-error ctx ex default-budget true))
  ([ctx ex default-budget redirect?]
   (let [iterations     (get-in ctx [:phase :iterations] 0)
         max-iterations (get-in ctx [:phase :budget :iterations] default-budget)
         on-fail        (when redirect? (get-in ctx [:phase-config :on-fail]))
         error-map      (exception-error ex)]
     (cond
       (< iterations max-iterations)
       (-> ctx
           (update-in [:phase :iterations] (fnil inc 0))
           (assoc-in  [:phase :last-error] (ex-message ex))
           (assoc-in  [:phase :status]     :retrying))

       on-fail
       ;; Phase 4b: emit verdict instead of request-redirect. The FSM's
       ;; guarded `:phase/fail` array dispatches via the
       ;; `:verdict/terminal?` guard (false for :repair-requested) and
       ;; takes the on-fail branch with the `:redirect/inc-count`
       ;; action — the SINGLE accounting site.
       (-> ctx
           (assoc :phase (fail-phase (:phase ctx) error-map))
           (assoc-in [:phase :verdict] :repair-requested)
           (assoc-in [:phase :result :output :phase/verdict] :repair-requested))

       :else
       (assoc ctx :phase (fail-phase (:phase ctx) error-map))))))

;------------------------------------------------------------------------------ Layer 2

;; Pipeline construction
(defn ^{:stratum 2} build-pipeline
  "Build interceptor pipeline from workflow config.

   Arguments:
     workflow - Workflow map with :workflow/pipeline vector

   Returns:
     Vector of interceptor maps"
  [workflow]
  (ensure-phase-implementations-loaded!)
  (mapv get-phase-interceptor (:workflow/pipeline workflow)))

(defn ^{:stratum 2} validate-pipeline
  "Validate a workflow pipeline configuration.

   Arguments:
     workflow - Workflow map

   Returns:
     {:valid? bool :errors [...] :warnings [...]}"
  [workflow]
  (ensure-phase-implementations-loaded!)
  (let [pipeline (:workflow/pipeline workflow)
        known-phases (list-phases)
        errors (atom [])
        warnings (atom [])]

    (when (empty? pipeline)
      (swap! errors conj {:error :empty-pipeline
                          :message "Workflow pipeline is empty"}))

    (doseq [{:keys [phase on-fail on-success] :as _config} pipeline]
      (when-not (contains? known-phases phase)
        (swap! errors conj {:error :unknown-phase
                            :phase phase
                            :message (str "Unknown phase: " phase)}))

      (when (and on-fail (not (contains? known-phases on-fail)))
        (swap! warnings conj {:warning :unknown-on-fail-target
                              :phase phase
                              :target on-fail}))

      (when (and on-success (not (contains? known-phases on-success)))
        (swap! warnings conj {:warning :unknown-on-success-target
                              :phase phase
                              :target on-success})))

    {:valid? (empty? @errors)
     :errors @errors
     :warnings @warnings}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; List available phases
  (list-phases)
  ;; => #{:plan :implement :verify :review :release :done}

  ;; Get defaults for a phase
  (phase-defaults :implement)
  ;; => {:agent :implementer :gates [:syntax :lint] :budget {...}}

  ;; Get interceptor with defaults
  (get-phase-interceptor {:phase :plan})

  ;; Get interceptor with overrides
  (get-phase-interceptor {:phase :implement
                          :budget {:tokens 50000}
                          :gates [:syntax :lint :no-secrets]})

  ;; Build pipeline from workflow
  (def workflow {:workflow/id :test
                 :workflow/pipeline [{:phase :plan}
                                     {:phase :implement}
                                     {:phase :done}]})
  (build-pipeline workflow)

  ;; Validate pipeline
  (validate-pipeline workflow)

  :leave-this-here)
