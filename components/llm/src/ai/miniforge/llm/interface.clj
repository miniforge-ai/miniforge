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
(ns ai.miniforge.llm.interface
  "API surface class 1 (internal EDN). LLM client and model destinations.
   Supports the CLI, HTTP and mock backends."
  (:require
   [ai.miniforge.llm.cancellation :as cancellation]
   [ai.miniforge.llm.cost :as cost]
   [ai.miniforge.llm.cost-estimate :as cost-estimate]
   [ai.miniforge.llm.destination :as destination]
   [ai.miniforge.llm.destination-spec :as destination-spec]
   [ai.miniforge.llm.interface.protocols.llm-client :as p]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.governed :as governed]
   [ai.miniforge.llm.protocols.impl.llm-client.responses :as responses]
   [ai.miniforge.llm.protocols.impl.llm-client.subprocess :as subprocess]
   [ai.miniforge.llm.protocols.records.llm-client :as records]
   [ai.miniforge.llm.progress-monitor :as pm]
   [ai.miniforge.llm.model-registry :as registry]
   [ai.miniforge.llm.model-selector :as selector]
   [ai.miniforge.llm.usage-ledger :as usage-ledger]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ModelBinding
  "Malli schema for one tenant's versioned reference to a provider account.
   The host supplies immutable capability identity separately from any grant."
  destination-spec/ModelBinding)

(def ^{:stratum 0} DestinationDescriptor
  "Malli schema for a binding and the verified profile it resolves to.
   The route names the first processor and, for intermediaries, every
   onward processor. Shape alone conveys no trust or authority."
  destination-spec/DestinationDescriptor)

(def ^{:stratum 0} resolve-model-destination
  "Resolve [catalog target runtime now] to :destination and :binding-digest
   or an ineligible-destination anomaly. The trusted host supplies current
   :bindings keyed by [tenant-id binding-id] and :verified-providers keyed
   by [tenant-id account-ref backend model]. Each verification covers the
   entire processing route. Never populate either table from a model.

   Supply the actual credential's verified account reference in target,
   the effective client config in runtime (an independently observed
   :observed-endpoint is mandatory for CLIs), and an Instant. Re-resolve
   at each use. No credential lookup, grant check or dispatch occurs."
  destination/resolve-model-destination)

;; Backend information
(def ^{:stratum 0} backends
  "Available CLI backends."
  impl/backends)

(def ^{:stratum 0} removed-backends
  "Backends miniforge no longer runs: {keyword reason}. `create-client`
   refuses one with its reason."
  impl/removed-backends)

(def ^{:stratum 0} codex-abilities
  "Everything a Codex call can be granted: `:shell`, `:write`, `:image`
   (read an image file), `:image-generation` (make or edit an image, which
   sends the image files it edits to the provider), `:apps` (the tools of the
   apps connected to a ChatGPT sign-in), `:web` (search it) and `:sub-agents`. A request grants what it names, a set under
   `[:supervision :codex :abilities]`; Codex starts with the rest turned off."
  impl/codex-abilities)

(def ^{:stratum 0} create-usage-ledger
  "A new usage ledger for `create-client`'s `:usage-ledger` option. Every
   call a client with the ledger completes adds its tokens and cost; read
   the totals with `usage-totals`.
   (create-usage-ledger)"
  usage-ledger/create-ledger)

(def ^{:stratum 0} record-usage!
  "Add a call made outside a client (for example a backend preflight run
   by the CLI) to a usage ledger. `response` is an LLM response map:
   `:tokens`, `:cost-usd`, `:usage-unavailable?`. Returns `response`.
   (record-usage! ledger response)"
  usage-ledger/record!)

(defn ^{:stratum 0} client-usage-ledger
  "The usage ledger `client` was created with, or nil."
  [client]
  (:usage-ledger client))

(defn ^{:stratum 0} usage-totals
  "The totals in a usage ledger: `:calls`, `:tokens`, `:cost-usd`, plus
   `:tokens-unavailable?` / `:cost-unavailable?` when part of either is
   unknown."
  [ledger]
  @ledger)

(def ^{:stratum 0} call-with-cancel-signal
  "Call f with `cancelled?` (a zero-argument function) as the cancel check
   for the LLM calls it makes: once it returns true, a streaming call in
   flight kills the agent's process tree and returns a `:cancelled`
   timeout, and a later call does so as soon as it starts.
   (call-with-cancel-signal cancelled? f)"
  cancellation/call-with-cancel-signal)

(defn ^{:stratum 0} backend-prompt-via
  "Given a backend entry from `backends`, return how its CLI expects the
   user prompt: `:argv` (prompt is an argument, supplied by the entry's
   `:args-fn`) or `:stdin` (argv carries a placeholder such as codex's
   `-` and the prompt must be piped to the process). A backend that
   declares nothing gets `:argv`.

   Callers building a backend command themselves must pass the result
   into `:args-fn` as `:prompt-via` and honor it when starting the
   process. Not doing so is how the CLI preflight probe came to send
   codex an empty prompt: `codex-args` saw no `:prompt-via`, defaulted
   to stdin, emitted the `-` placeholder, and the prompt went nowhere.

   The impl's own `resolve-prompt-via` answers the same question for
   the in-brick call path; `backend-prompt-via-matches-impl-test` pins
   the two together."
  [backend-config]
  (get backend-config :prompt-via :argv))

;; Re-export protocol for public API
(def ^{:stratum 0} LLMClient
  "Protocol clients implement for LLM interaction; the public extensibility
   point for custom backends. Methods: complete* [this request] -> result
   map ({:success true :content :usage} or {:success false :error :anomaly});
   complete-stream* [this request on-chunk] -> same result map, invoking
   on-chunk per parsed stream chunk/event (text deltas, which may span
   multiple tokens, plus tool-use and heartbeat events); get-config [this]
   -> the client's config map."
  p/LLMClient)

;; Client creation
(defn ^{:stratum 0} create-client
  "Create a new LLM client.

   Options:
   - :backend - Backend keyword - default :codex. CLI backends:
                :opencode, :codex, :claude, :echo. HTTP
                backends: :ollama, :anthropic-api, :openai-api,
                :gemini-api, :openai-compat, :openrouter.
   - :model   - Optional model id passed through to the backend
   - :api-key - Optional API key for the direct HTTP providers;
                falls back to the backend's :api-key-env variable
   - :isolated? - Optional; true keeps every call off the operator's
                Claude Code setup (no built-in tools, user settings,
                hooks, plugins, or skills). For single-turn completions
                that need no tools; claude backend only. A claude call
                outside an artifact session is isolated without it.
   - :network-access? - Optional boolean; true lets the commands the
                Codex agent runs in its workspace-write sandbox reach
                the network. codex backend only; anything else throws.
   - :logger  - Optional logger for request/response logging

   Example:
     (create-client)                    ; uses codex CLI
     (create-client {:backend :opencode}) ; uses OpenCode CLI
     (create-client {:backend :claude :logger my-logger})
     (create-client {:backend :anthropic-api :model \"claude-opus-4-8\"})"
  ([] (records/create-client))
  ([opts] (records/create-client opts)))

(defn ^{:stratum 0} backend-for-model
  "Look up the backend keyword for a model-id string.
   Returns :claude, :codex, :gemini-api, :ollama, etc. based on the model
   catalog; every catalog backend is one `create-client` accepts.
   For a model-id the catalog does not list, returns `not-found`, which
   defaults to :codex. Pass nil as `not-found` to tell an unlisted model
   apart from a listed one."
  ([model-id] (backend-for-model model-id :codex))
  ([model-id not-found]
   (or (->> registry/model-registry
            vals
            (filter #(= (:model-id %) model-id))
            first
            :backend)
       not-found)))

(defn ^{:stratum 0} catalog-backend-for-model
  "The catalog backend whose models `model-id` belongs to, read through a
   provider prefix: the catalog backend of the id, or of the id after its
   prefix, else of the catalog models whose :provider is the prefix
   (\"anthropic/claude-sonnet-4-5\" is :claude). nil when the catalog knows
   neither the model nor its provider."
  [model-id]
  (let [[_ prefix bare-id] (re-matches #"([^/]+)/(.+)" (str model-id))
        models             (vals registry/model-registry)
        backend-where      (fn [k v] (:backend (first (filter #(= v (k %)) models))))]
    (or (backend-where :model-id (str model-id))
        (when bare-id
          (or (backend-where :model-id bare-id)
              (backend-where :provider (keyword prefix)))))))

(defn ^{:stratum 0} client-backend
  "Return the backend keyword configured for an LLM client, or nil when
   `client` is not an LLMClient."
  [client]
  (when (satisfies? p/LLMClient client)
    (-> client
        p/get-config
        :backend)))

(defn ^{:stratum 0} client-network-access?
  "True when `client` is an LLMClient created with `:network-access? true`
   (its Codex agent's commands may reach the network); false otherwise."
  [client]
  (and (satisfies? p/LLMClient client)
       (true? (:network-access? (p/get-config client)))))

(defn ^{:stratum 0} governed-client
  "`client` marked for a governed run (N11 §6.1): from then on a call on a
   CLI backend that would start the agent CLI as a host process returns a
   failed response whose anomaly is :unauthorized with subtype
   :anomalies.llm/host-exec-refused, and starts nothing. Only a capsule
   exec function (`capsule-exec-fn`) runs such a call. A client derived
   from a marked one with `assoc` or `assoc-in`, as an agent role's model
   is set, stays marked. A value that is not a map is returned unchanged."
  [client]
  (governed/governed-client client))

(defn ^{:stratum 0} client-governed?
  "True when `client` is an LLMClient marked for a governed run
   (`governed-client`); false otherwise."
  [client]
  (and (satisfies? p/LLMClient client)
       (true? (:governed? (p/get-config client)))))

(defn ^{:stratum 0} client-with-model
  "A client derived from `client` that sends `model` and keeps everything
   else: backend, exec functions, usage ledger and settings, the governed
   mark (`governed-client`) included. Derive a client this way rather than
   create one from another client's backend, which would drop the mark."
  [client model]
  (assoc-in client [:config :model] model))

(defn ^{:stratum 0} client-model
  "Return the model id an LLM client sends, or nil when it names none (the
   backend's default applies) or `client` is not an LLMClient."
  [client]
  (when (satisfies? p/LLMClient client)
    (-> client
        p/get-config
        :model)))

(defn ^{:stratum 0} mock-client
  "Create a mock client for testing.

   Options:
   - :output   - Mock output string to return
   - :outputs  - Vector of outputs for sequential calls
   - :exit     - Exit code (default 0)

   Each output reaches the client as the Claude CLI's result object: a
   buffered call reads it as its output, a streamed call as its one stream
   line, and both take the outputs in turn. A mock client starts no
   process on either path, so it does not carry the mark a config that
   requires governed execution gives `create-client`'s clients.

   Example:
     (mock-client {:output \"Hello!\"})
     (mock-client {:outputs [\"First\" \"Second\" \"Third\"]})"
  [{:keys [output outputs exit] :or {exit 0}}]
  (let [exec-fn (if outputs
                  (impl/mock-exec-fn-multi (mapv #(completion/mock-claude-output % 0) outputs))
                  (impl/mock-exec-fn (completion/mock-claude-output (or output "Mock response") exit)
                                     :exit exit))]
    (update (records/create-client {:backend :claude
                                    :exec-fn exec-fn
                                    :stream-exec-fn (completion/mock-stream-exec-fn exec-fn)})
            :config dissoc :require-governed?)))

;; Completion API
(defn ^{:stratum 0} complete
  "Send a completion request to the LLM.

   Arguments:
   - client  - Client created by create-client or mock-client
   - request - Request map with:
     - :prompt    - Direct prompt string, OR
     - :messages  - Vector of message maps [{:role \"user\" :content \"...\"}]
     - :system    - Optional system prompt string
     - :max-tokens - Optional max tokens (claude backend only)
     - :effort  - Optional reasoning effort (:low, :medium, :high, ...);
                  the claude and codex backends pass it to their CLI,
                  other backends ignore it

   Returns:
   - On success: {:success true :content \"...\" :usage {...}}
   - On failure: {:success false :error {:type \"...\" :message \"...\"}}

   Example:
     (complete client {:prompt \"What is 2+2?\"})

     (complete client
               {:system \"You are a helpful coding assistant.\"
                :messages [{:role \"user\" :content \"Write hello world\"}]})"
  [client request]
  (p/complete* client request))

(defn ^{:stratum 0} complete-stream
  "Send a streaming completion request to the LLM.

   Arguments:
   - client   - Client created by create-client
   - request  - Request map (same as complete)
   - on-chunk - Callback function (fn [chunk-data])
                Called with {:delta \"...\" :done? false :content \"accumulated\"} for each chunk
                Called with {:delta \"\" :done? true :content \"full text\"} when complete

   Returns: Same format as complete (final result)

   Note: Falls back to non-streaming for backends that don't support it.
   A CLI stream that exits successfully with no content, tool calls or
   usage is retried once through the non-streaming path, unless the
   request sets `:empty-stream-fallback? false`; then it is returned as
   it is, with no second provider call.

   Example:
     (complete-stream client
                      {:prompt \"Write a story\"}
                      (fn [{:keys [delta done? content]}]
                        (when-not done?
                          (print delta)
                          (flush))))"
  [client request on-chunk]
  (p/complete-stream* client request on-chunk))

;; Response helpers
(defn ^{:stratum 0} success?
  "Check if a response was successful."
  [response]
  (:success response))

(defn ^{:stratum 0} get-content
  "Extract content from a successful response."
  [response]
  (:content response))

(defn ^{:stratum 0} get-error
  "Extract error details from a failed response."
  [response]
  (:error response))

(defn ^{:stratum 0} rate-limited?
  "Check if a response indicates the provider rate-limited the request."
  [response]
  (= :anomalies.agent/rate-limited (:anomaly response)))

(def ^{:stratum 0} max-turns-cut?
  "Check if the CLI ended a response's run at its --max-turns budget, so
   the agent stopped before it finished: whether the call succeeded (older
   Claude CLIs exit 0 on the cut) or failed (current ones exit 1). False
   for a run the client cut (an adaptive timeout), which routes as one."
  responses/max-turns-cut?)

;; Progress Monitoring
(defn ^{:stratum 0} create-progress-monitor
  "Create a progress monitor for tracking workflow activity.

   Options:
   - :max-total-ms - Hard timeout limit (default: 600000ms)
   - :min-activity-interval-ms - Minimum time between activities (default: 5000ms)

   Returns: Atom containing monitor state.

   Example:
     (create-progress-monitor {:max-total-ms 300000})"
  [opts]
  (pm/create-progress-monitor opts))

(defn ^{:stratum 0} record-chunk!
  "Record a streaming chunk as activity.

   Arguments:
   - monitor - Progress monitor atom (from create-progress-monitor)
   - chunk-content - String content of the chunk

   Returns: Boolean indicating if this was meaningful progress.

   Example:
     (record-chunk! monitor \"Analyzing code...\")"
  [monitor chunk-content]
  (pm/record-chunk! monitor chunk-content))

(defn ^{:stratum 0} record-file-write!
  "Record a file write as activity.

   Arguments:
   - monitor - Progress monitor atom
   - file-path - Path of file that was written

   Example:
     (record-file-write! monitor \"src/foo.clj\")"
  [monitor file-path]
  (pm/record-file-write! monitor file-path))

(defn ^{:stratum 0} check-timeout
  "Check if monitor has timed out.

   Arguments:
   - monitor - Progress monitor atom

   Returns:
   - nil while within the hard limit (:max-total-ms)
   - {:type :hard-limit
      :message \"...\"
      :elapsed-ms ...
      :stats {...}} if timed out

   Example:
     (when-let [timeout (check-timeout monitor)]
       (println \"Timeout:\" (:message timeout)))"
  [monitor]
  (pm/check-timeout monitor))

(defn ^{:stratum 0} get-stats
  "Get current progress monitor statistics.

   Arguments:
   - monitor - Progress monitor atom

   Returns:
   - {:chunks int
      :unique-chunks int
      :files-written int
      :is-active? boolean
      :time-since-activity-ms int
      :elapsed-ms int}

   Example:
     (let [stats (get-stats monitor)]
       (println \"Chunks:\" (:chunks stats)))"
  [monitor]
  (pm/get-stats monitor))

;; Model Selection API
(defn ^{:stratum 0} get-model
  "Get a model's full profile by keyword.

   Example:
     (get-model :opus-4.6)
     (get-model :sonnet-4.6)"
  [model-key]
  (registry/get-model model-key))

(defn ^{:stratum 0} context-window-for-model-id
  "Context window (max input tokens) for a backend model-id string
   (e.g. \"claude-opus-4-6\"), or nil when uncatalogued. See N12 §2."
  [model-id]
  (registry/context-window-for-model-id model-id))

(defn ^{:stratum 0} prompt-size-telemetry
  "Pre-flight size gauge over the assembled system + user prompt:
   {:system-chars :user-chars :total-chars :estimated-input-tokens}.
   See N12 §3."
  [system prompt]
  (impl/prompt-size-telemetry system prompt))

(defn ^{:stratum 0} get-models-by-capability
  "Get models meeting or exceeding a capability level.

   Example:
     (get-models-by-capability :reasoning :excellent)"
  [capability min-level]
  (registry/get-models-by-capability capability min-level))

(defn ^{:stratum 0} get-models-by-use-case
  "Get models that support a specific use-case.

   Example:
     (get-models-by-use-case :code-implementation)"
  [use-case]
  (registry/get-models-by-use-case use-case))

(defn ^{:stratum 0} recommend-models-for-task-type
  "Get recommended models for a task type.

   Example:
     (recommend-models-for-task-type :thinking-heavy)"
  [task-type]
  (registry/recommend-models-for-task-type task-type))

(defn ^{:stratum 0} select-model
  "Select optimal model based on task classification.

   Arguments:
   - task-classification - Map with :type, :confidence, :reason
   - config - Optional configuration map (:strategy, :logger)
   - constraints - Optional constraints map (:context-size, :cost-limit,
     :require-local)

   Returns a selection map; :sonnet-4.6 with :fallback-used true when
   nothing qualifies. A :not-found anomaly instead when the model it would
   return fails a constraint the caller set (:require-local,
   :context-size, :cost-limit).

   Example:
     (select-model {:type :execution-focused
                    :confidence 0.9
                    :reason \"Code implementation\"})"
  ([task-classification]
   (selector/select-model task-classification))
  ([task-classification config]
   (selector/select-model task-classification config))
  ([task-classification config constraints]
   (selector/select-model task-classification config constraints)))

(defn ^{:stratum 0} select-model-for-phase
  "Select model for a workflow phase.

   Example:
     (select-model-for-phase :plan)
     (select-model-for-phase :implement)"
  [phase & {:keys [config constraints]}]
  (selector/select-model-for-phase phase :config config :constraints constraints))

(defn ^{:stratum 0} explain-selection
  "Generate user-facing explanation of model selection.

   Example:
     (explain-selection selection)"
  [selection]
  (selector/explain-selection selection))

(defn ^{:stratum 0} agent-env
  "The environment the llm client gives an agent CLI process: miniforge's
   own environment filtered by the :agent-env allowlist in
   llm/client-defaults.edn. For callers that start a backend CLI
   themselves, such as the backend preflight probe."
  []
  (subprocess/agent-env))

;; Capsule integration
(def ^{:stratum 0} capsule-exec-fn
  "An exec function that runs each buffered agent CLI call in a task
   capsule, given a capsule map {:executor :env-id :workdir :execute!
   :copy-to!} (the executor's own functions, passed in). A client built
   with it keeps the system prompt in argv, not in a temp file the capsule
   need not see. Its metadata marks it as a capsule exec function, so a
   caller that wraps it must keep that metadata."
  impl/capsule-exec-fn)

(def ^{:stratum 0} capsule-stream-exec-fn
  "The streaming counterpart of `capsule-exec-fn`, for a client's
   :stream-exec-fn. Its capsule map carries :exec-argv and :copy-to!: the
   host runs only the executor's exec argv (`podman exec`, `kubectl exec`)
   and reads its output, and the CLI runs in the capsule."
  impl/capsule-stream-exec-fn)

;; Cost estimation — single source of truth for token → USD pricing.
;; See ai.miniforge.llm.cost for the table and the arithmetic; this
;; re-export lets agent / workflow callers reach pricing without
;; depending on the impl namespace directly.
(def ^{:stratum 0} estimate-cost
  "Estimate USD from {:input-tokens N :output-tokens N} usage and a
   model-id string. Returns 0.0 for unknown / unpriced models.
   See ai.miniforge.llm.cost/estimate-cost."
  cost/estimate-cost)

(def ^{:stratum 0} known-cost-estimate
  "The cost-table estimate for `usage` on `model-id`, or nil when it cannot
   be known: a missing count, prompt-cache tokens, an unpriced model, or a
   prompt beyond the price's range."
  cost-estimate/known-estimate)

(def ^{:stratum 0} pricing-for-model
  "Look up {:input-per-1m :output-per-1m} pricing for a model-id.
   Returns nil when the model isn't in the cost table."
  cost/pricing-for-model)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} backend-credential-env
  "Env var names `backend` (a `backends` key) reads its credential from: a
   CLI backend's :credential-env and an HTTP backend's :api-key-env. A nil
   or unknown backend has none."
  [backend]
  (let [{:keys [credential-env api-key-env]} (get backends backend)]
    (cond-> (set credential-env)
      api-key-env (conj api-key-env))))

(defn ^{:stratum 1} backend-serves-model?
  "False when `backend` serves one catalog family (its :catalog-backend in
   backends.edn) and `model-id` belongs to another
   (`catalog-backend-for-model`): gpt-5.4 on :claude, an anthropic/ id on
   :codex. True otherwise. A routing backend (opencode, openrouter,
   openai-compat) takes any model, and a model the catalog does not know
   may be newer than the catalog."
  [backend model-id]
  (let [served (get-in backends [backend :catalog-backend])
        family (catalog-backend-for-model model-id)]
    (or (nil? served) (nil? family) (= served family))))

(defn ^{:stratum 1} create-client-for-model
  "Create a new LLM client using the appropriate backend for a model-id.
   Looks up the model in the catalog to determine backend."
  [model-id]
  (create-client {:backend (backend-for-model model-id)}))

(defn ^{:stratum 1} chat
  "Convenience function for simple single-turn chat.

   Arguments:
   - client  - Client created by create-client
   - prompt  - User message string
   - opts    - Optional map with :system, :max-tokens

   Example:
     (chat client \"What is 2+2?\")
     (chat client \"Explain monads\" {:system \"Be concise.\"})"
  ([client prompt]
   (chat client prompt {}))
  ([client prompt opts]
   (complete client (assoc opts :prompt prompt))))

(defn ^{:stratum 1} chat-stream
  "Convenience function for streaming single-turn chat.

   Arguments:
   - client   - Client created by create-client
   - prompt   - User message string
   - on-chunk - Callback for streaming chunks
   - opts     - Optional map with :system, :max-tokens

   Example:
     (chat-stream client
                  \"Tell me a story\"
                  (fn [{:keys [delta]}] (print delta)))"
  ([client prompt on-chunk]
   (chat-stream client prompt on-chunk {}))
  ([client prompt on-chunk opts]
   (complete-stream client (assoc opts :prompt prompt) on-chunk)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a client with claude CLI (default)
  (def client (create-client))

  ;; Create a client with echo backend (for testing)
  (def client (create-client {:backend :echo}))

  ;; Simple chat
  (chat client "What is 2+2?")

  ;; With system prompt
  (chat client "Explain quantum computing"
        {:system "Explain simply, as if to a child."})

  ;; Full completion request
  (complete client
            {:system "You are a Clojure expert."
             :messages [{:role "user" :content "Write a recursive fibonacci"}]
             :max-tokens 1000})

  ;; Mock client for testing
  (def test-client (mock-client {:output "42"}))

  (chat test-client "What is the answer?")
  ;; => {:success true, :content "42", ...}

  ;; Multiple mock responses
  (def multi-client (mock-client {:outputs ["First" "Second" "Third"]}))
  (chat multi-client "1") ;; => "First"
  (chat multi-client "2") ;; => "Second"

  ;; Check response
  (let [resp (chat test-client "Hi")]
    (when (success? resp)
      (println "Got:" (get-content resp))))

  :leave-this-here)
