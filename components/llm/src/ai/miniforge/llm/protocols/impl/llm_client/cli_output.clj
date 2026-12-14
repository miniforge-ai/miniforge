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
(ns ai.miniforge.llm.protocols.impl.llm-client.cli-output
  "Agent CLI output: the Claude and Codex stream-line parsers and the
   accumulator that folds parsed lines, and the classification of CLI
   output into the response contract (buffered and streamed, success and
   error, rate limits, the terminated-by marker)."
  (:require
   [clojure.string :as str]
   [cheshire.core :as json]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.progress-monitor :as pm]
   [ai.miniforge.llm.protocols.impl.llm-client.prompts :as prompts]
   [ai.miniforge.llm.protocols.impl.llm-client.responses :as responses]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.logging.interface :as log]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;; Stream parser functions
(defn ^{:stratum 0} parsed-usage
  [usage]
  ;; Keep the numeric map shape for existing accumulators. A stricter
  ;; consumer can distinguish absent fields from malformed present ones.
  (when (map? usage)
    (let [fields {:input_tokens :input-tokens :output_tokens :output-tokens
                  :cache_creation_input_tokens :cache-creation-input-tokens
                  :cache_read_input_tokens :cache-read-input-tokens}
          present (reduce-kv (fn [acc raw normalized]
                               (if (contains? usage raw) (assoc acc normalized (get usage raw)) acc))
                             {} fields)
          bad-fields (set (keep (fn [[k value]] (when-not (number? value) k)) present))]
      (when (seq present)
        (with-meta (apply dissoc present bad-fields) {:llm/invalid-usage-fields bad-fields})))))

(defn ^{:stratum 0} fold-message-usage
  "Fold one assistant message's usage into the running usage map.

   - Input-side counts (:input-tokens, :cache-*-input-tokens) describe
     that API call's whole context, so the LATEST one is the run's
     current context size. Summing them would inflate
     `context-overflow-by-usage?` into a false overflow on any long run
     that was cut before its result frame.
   - :output-tokens is per call and accumulates.
   - Claude Code emits one `assistant` event per content block, each
     carrying the same message `usage`; `message-id` dedupes those so a
     text + tool_use message folds once. The id rides as metadata so the
     usage map keeps the plain `{:input-tokens .. :output-tokens ..}`
     shape callers compare and serialize."
  [prev message-id usage]
  (let [prev (or prev {})]
    (if (and message-id (= message-id (::message-id (meta prev))))
      prev
      (-> (merge prev (dissoc usage :output-tokens))
          (cond-> (contains? usage :output-tokens)
            (update :output-tokens (fnil + 0) (:output-tokens usage)))
          (vary-meta assoc ::message-id message-id)))))

(def ^{:stratum 0} ^:private cli-written-model
  "The model the Claude CLI names on an assistant message it wrote itself
   (its rate-limit notice, an API error), not the model's answer."
  "<synthetic>")

(defn ^{:stratum 0} rate-limited?
  "True when `content` is a CLI rate-limit notice rather than an answer.
   The Claude CLI exits 0 and prints the notice as its whole output
   (\"You've hit your limit - resets 7pm (America/Los_Angeles)\"), so the
   check reads only output of at most 300 characters, and only notice
   phrasing: an answer about a PR that adds a rate limit or returns HTTP
   429 is not a notice."
  [content]
  (and (string? content)
       (<= (count (str/trim content)) 300)
       (some? (re-find #"(?i)you've hit your (?:\w+ )?limit|usage limit reached|too many requests|rate limit(?:ed| exceeded| reached)\b|resets \d+[ap]m"
                       content))))

(defn ^{:stratum 0} record-parsed-progress!
  [progress-monitor parsed accumulated-content]
  (cond
    (:tool-use parsed)
    (pm/record-activity!
     progress-monitor
     (str "tool-use:"
          (or (:tool-name parsed)
              (some->> (:tool-names parsed) seq sort (str/join ","))
              "unknown")))

    ;; Tool-result events are liveness signals — use a stable activity
    ;; key (not the call-id) so :unique-chunks stays bounded across long
    ;; tool-heavy runs.
    (:tool-result parsed)
    (pm/record-activity! progress-monitor :tool-result)

    (:heartbeat parsed)
    (pm/record-activity! progress-monitor :stream-heartbeat)

    (contains? parsed :done?)
    (pm/record-activity! progress-monitor :stream-result)

    :else
    (pm/record-chunk! progress-monitor @accumulated-content)))

(def ^{:stratum 0} ^:private timeout-type->terminated-by
  "Adaptive-timeout `:type` → the `:llm/terminated-by` marker a cut run
   carries on its response. The marker names the CLIENT-SIDE reason the
   run ended before the model finished, so a role can branch on it
   without re-parsing the timeout envelope. `:hard-limit` is renamed to
   `:max-total` because that is the knob (`:max-total-ms`) an operator
   turns to change it."
  {:hard-limit   :max-total
   :stagnation   :stagnation
   :stream-idle  :stream-idle
   :network-drop :network-drop})

(defn ^{:stratum 0} message-preview
  "Return the last up-to-500 characters of content for post-mortem diagnostics.
   Returns nil when content is blank."
  [content]
  (when (seq content)
    (subs content (max 0 (- (count content) 500)))))

(defn ^{:stratum 0} blank-streaming-success?
  "True when the streaming transport exited 0 but produced no useful parsed output.

   This is the Claude failure mode observed in dogfood on 2026-05-02:
   the process exited successfully, emitted no parsed stdout blocks, no tool calls,
   and left the planner with an empty assistant turn. In that case we retry once
   through the non-streaming path before classifying the invocation as failed."
  [exit-code final-content tool-call-count usage]
  (and (zero? exit-code)
       (str/blank? final-content)
       (zero? tool-call-count)
       (nil? usage)))

(defn ^{:stratum 0} ^:private codex-error-delta
  "The text a Codex failed turn or error event appends: its message, or the
   catalog's placeholder when the event carries none."
  [message]
  (msg/t :cli-output.system/codex-stream-error
         {:message (or message (msg/t :cli-output.system/codex-error-unknown))}))

(defn ^{:stratum 0} error-response [output exit-code stderr]
  (let [error-message (if (and stderr (str/blank? output)) stderr output)]
    (responses/llm-error :anomalies.agent/llm-error "cli_error" (str/trim error-message)
               {:exit-code exit-code :stderr stderr :stdout output})))

(defn ^{:stratum 0} complete-usage?
  "True when `usage` reports both an input and an output token count. A
   final usage event without both, per-message usage with no final event
   (a Claude run cut before its result frame), or none at all leaves the
   call's consumption a lower bound."
  [usage]
  (and (number? (:input-tokens usage)) (number? (:output-tokens usage))))

(defn ^{:stratum 0} stream-parse-anomaly
  "The anomaly a stream parser returns for a line it could not parse,
   instead of nil: the backend, the error, and the line's length and
   first `[:stream :parse-anomaly-preview-chars]` characters. The caller
   counts and logs it; a dropped `result` line would otherwise lose the
   run's usage with no trace."
  [backend line ex]
  (let [preview-chars (settings/client-default [:stream :parse-anomaly-preview-chars])]
    (anomaly/anomaly :fault
                     (msg/t :cli-output.system/unparseable-stream-line
                            {:backend (name backend)
                             :error (or (ex-message ex) (str (type ex)))})
                     {:backend backend
                      :line-length (when (string? line) (count line))
                      :line-preview (when (string? line)
                                      (subs line 0 (min (count line) preview-chars)))})))

(defn ^{:stratum 0} record-parse-anomaly
  "Fold one stream-parse anomaly into `{:count n :samples [...]}`. Every
   anomaly counts; only the first `[:stream :parse-anomaly-samples]` are
   kept, so a CLI that writes nothing but unparseable lines cannot grow
   the run's memory. A sample drops `:anomaly/at`: a `java.time.Instant`
   prints as `#object[...]`, which the EDN log reader cannot read back,
   and the report goes to the log and onto the response."
  [state parse-anomaly]
  (let [{:keys [samples] :as counted} (update state :count (fnil inc 0))
        sample-limit (settings/client-default [:stream :parse-anomaly-samples])]
    (if (< (count samples) sample-limit)
      (update counted :samples (fnil conj []) (dissoc parse-anomaly :anomaly/at))
      counted)))

(defn ^{:stratum 0} log-parse-anomalies!
  "Log one warning for a stream's parse-anomaly `report` when it holds any,
   and return the report. Called as soon as the stream ends, before any
   empty-stream fallback call, so a failing fallback cannot lose it."
  [logger backend report]
  (when (and logger (seq report))
    (log/warn logger :system :agent/stream-parse-anomalies
              {:data (assoc report :backend backend)}))
  report)

(defn ^{:stratum 0} result-stop-reason
  "Claude Code ends a --max-turns cut with stop_reason \"tool_use\" and
   reports the cut as terminal_reason \"max_turns\" / subtype
   \"error_max_turns\"; either reads as the max-turns stop reason."
  [data]
  (if (or (= responses/max-turns-stop-reason (:terminal_reason data))
          (= "error_max_turns" (:subtype data)))
    responses/max-turns-stop-reason
    (:stop_reason data)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parse-codex-stream-line
  "Parse a line from Codex CLI streaming output.

   `codex exec --json` emits JSONL events (`ThreadEvent` in
   codex-rs/exec/src/exec_events.rs):
   - thread.started: session began; parsed to a heartbeat carrying
     :invocation-id (the thread id), because item ids restart per exec
   - turn.started: turn began
   - item.started / item.updated: an item in progress (not parsed)
   - item.completed: agent_message, reasoning, and the native tool items
     command_execution, file_change, mcp_tool_call, collab_tool_call and
     web_search
   - turn.completed: carries usage data (and finish_reason, when present)
   - turn.failed / error: failure events, marked `:error? true` so a
     buffered reader can keep their text apart from the answer

   A native tool item parses to one tool-use signal on its item.completed
   event only. The exec event processor emits item.completed once per
   item, also for an item still running when the turn ends, and emits a
   file_change only as completed; counting item.started as well would
   count most calls twice. The tool name is the Codex item type, except
   for mcp_tool_call, which names the MCP tool. The signal also carries
   :tool-completed, because no later event closes the call, and
   :tool-error? from the item's status: true for failed or declined,
   false for completed, absent otherwise.

   Diagnostic fields returned on turn.completed:
   - :stop-reason   — normalized finish_reason (\"end_turn\", \"max_turns\", etc.)
   - :increment-turns — true, signalling the accumulator to bump its turn
     counter. A turn is one `codex exec` prompt; it is not a tool call.
   - :invocation-ended? — true (also on turn.failed): the exec ends here.
     A top-level error event does not end it.

   Arguments:
     line - String line from stream

   Returns: {:delta string :done? boolean :usage map}; nil for a blank
            line or an ignored event; a `stream-parse-anomaly` for a line
            that does not parse"
  [line]
  (try+
    (when-not (str/blank? line)
      (let [data (json/parse-string line true)]
        (case (:type data)
          ;; Agent message — the actual text output
          "item.completed"
          (let [item (:item data)
                item-type (:type item)
                ;; Outcome from the item's status; nil when it gives none
                ;; (web_search has no status; an item still in_progress
                ;; when the turn ended has no outcome yet).
                failed? (case (:status item)
                          ("failed" "declined") true
                          "completed" false
                          nil)
                ;; A tool item arrives here only once it has finished, so
                ;; the signal is a use and its completion in one:
                ;; :tool-completed tells the streaming callback to close
                ;; the call it opens.
                completed-call (cond-> {:delta "" :done? false
                                        :tool-use true :tool-completed true
                                        :tool-call-id (:id item)}
                                 (some? failed?) (assoc :tool-error? failed?))]
            (case item-type
              "agent_message"
              {:delta (str (:text item) "\n") :done? false}

              ;; MCP tool invocation — emit a tool-use signal so the
              ;; callback can publish :agent/tool-call with the real name
              "mcp_tool_call"
              (assoc completed-call
                     :tool-name (or (get-in item [:tool :name])
                                    (:tool item)
                                    (:tool_name item)
                                    (:name item)
                                    item-type))

              ;; Native Codex tools: shell commands, patch application,
              ;; sub-agent calls and web searches. Same signal as an MCP
              ;; call, named by the item type, so the run's tool count
              ;; includes the local work the session did.
              ("command_execution" "file_change" "collab_tool_call" "web_search")
              (assoc completed-call :tool-name item-type)

              ;; Native tool call (pre-MCP) — same treatment
              "tool_call"
              {:delta "" :done? false :tool-use true
               :tool-name (or (:name item) (:tool_name item))
               :tool-call-id (:id item)}

              ;; MCP tool result — emitted when MCP tool output is returned
              ;; to the model. Analogous to Claude's tool_result blocks:
              ;; surface :tool-result so downstream code can pair each
              ;; invocation with its outcome.
              "mcp_tool_result"
              {:delta        ""
               :done?        false
               :tool-result  true
               :tool-call-id (or (:tool_call_id item) (:id item))
               :tool-output  (:output item)
               :tool-error?  (boolean (:is_error item))}

              ;; Native tool result (pre-MCP) — same shape as mcp_tool_result.
              "tool_result"
              {:delta        ""
               :done?        false
               :tool-result  true
               :tool-call-id (or (:tool_call_id item) (:id item))
               :tool-output  (:output item)
               :tool-error?  (boolean (:is_error item))}

              ;; reasoning, todo_list and error items — ignored; reasoning
              ;; could be surfaced later as :agent/reasoning events
              nil))

          ;; Turn completed carries usage and optional finish_reason.
          ;; :increment-turns signals the stream-with-parser accumulator
          ;; to bump its turn counter (Codex equivalent of num_turns).
          "turn.completed"
          (let [usage (:usage data)
                stop-reason (responses/normalize-finish-reason (:finish_reason data))]
            (cond-> {:delta "" :done? true
                     :increment-turns true
                     :invocation-ended? true
                     ;; input/output stay present even when nil (existing
                     ;; contract); the cache and reasoning counts ride
                     ;; along only when Codex reports a number.
                     :usage (cond-> {:input-tokens (:input_tokens usage)
                                     :output-tokens (:output_tokens usage)}
                              (number? (:cached_input_tokens usage))
                              (assoc :cached-input-tokens (:cached_input_tokens usage))
                              (number? (:cache_write_input_tokens usage))
                              (assoc :cache-write-input-tokens
                                     (:cache_write_input_tokens usage))
                              (number? (:reasoning_output_tokens usage))
                              (assoc :reasoning-output-tokens
                                     (:reasoning_output_tokens usage)))}
              stop-reason (assoc :stop-reason stop-reason)))

          ;; Turn failed. turn.completed and turn.failed are the two
          ;; events after which the exec processor shuts down, so they
          ;; carry :invocation-ended?.
          "turn.failed"
          {:delta (codex-error-delta (get-in data [:error :message])) :done? true
           :error? true
           :invocation-ended? true}

          ;; A top-level error notification. The exec processor keeps
          ;; running after it (it can still reconcile items and emit
          ;; turn.failed), so it does not end the invocation.
          "error"
          {:delta (codex-error-delta (:message data)) :done? true :error? true}

          ;; Each `codex exec` starts a thread and numbers its items
          ;; item_0, item_1, ... afresh, so an item id is unique only
          ;; within one invocation. Surface the thread id; the streaming
          ;; callback qualifies the call ids that follow with it.
          "thread.started"
          (when-let [thread-id (:thread_id data)]
            {:delta "" :done? false :heartbeat true :invocation-id thread-id})

          ;; turn.started, item.started, item.updated — ignore
          nil)))
    ;; JVM Errors stay fatal; anything else, ex-info included (`Object`),
    ;; is a line this parser could not handle.
    (catch Error fatal
      (throw fatal))
    (catch Object _
      (stream-parse-anomaly :codex line (:throwable &throw-context)))))

(defn ^{:stratum 1} terminated-by
  "Return the `:llm/terminated-by` marker for an adaptive-timeout envelope,
   or nil when the run was not cut by the client (no envelope, or an
   envelope type outside the known taxonomy)."
  [timeout-info]
  (get timeout-type->terminated-by (:type timeout-info)))

(defn ^{:stratum 1} parse-claude-stream-line
  "Parse a line from Claude CLI streaming output.

   Claude CLI stream-json emits:
   - {\"type\":\"system\"} — one-shot init event; parsed to a heartbeat
     so it refreshes stream supervision once at session start. Its
     session_id, when present, rides as :announced-session-id, which the
     llm client and stream callbacks ignore; :session-id still comes only
     from the result frame, so a run cut before it is not offered for
     resume.
   - {\"type\":\"assistant\",\"message\":{\"content\":[{\"text\":\"...\"}]}} — content
   - {\"type\":\"tool_use\"} — tool invocation (carries :tool-use)
   - {\"type\":\"rate_limit_event\"} — periodic liveness pulse from
     the CLI; parsed to a heartbeat so it keeps the progress monitor
     alive while the model is mid-think (no assistant chunks yet)
   - {\"type\":\"result\"} — final usage / stop-reason envelope, and the
     `errors` an error result lists (`:errors`)

   Unrecognised event types also parse to a heartbeat — the stream
   stays alive even when the CLI introduces new event shapes the
   miniforge parser hasn't yet learned.

   Arguments:
     line - String line from stream

   Returns: {:delta string :done? boolean ...}; nil for a blank line; a
            `stream-parse-anomaly` for a line that does not parse"
  [line]
  (try+
    (when-not (str/blank? line)
      (let [data (json/parse-string line true)]
        (case (:type data)
          "assistant"
          (let [content-blocks (get-in data [:message :content])
                text-blocks (keep (fn [block]
                                    (when (= "text" (:type block))
                                      (:text block)))
                                  content-blocks)
                ;; Collect full tool_use block maps so we can extract :id
                ;; and :input alongside :name. One pass for all three fields.
                tool-blocks (keep (fn [block]
                                    (when (= "tool_use" (:type block)) block))
                                  content-blocks)
                ;; `keep :name` (not `map :name`) drops blocks without a
                ;; :name field so `(seq tool-names)` only goes truthy when
                ;; the assistant turn actually has named tool calls.
                tool-names (keep :name tool-blocks)
                text (str/join text-blocks)
                ;; Claude surfaces stop_reason on each assistant message.
                ;; Values: "end_turn" | "max_tokens" | "stop_sequence" |
                ;; "tool_use". A --max-turns cut ("max_turns") arrives on
                ;; the result frame. The accumulator tracks the LATEST —
                ;; that's the reason the overall turn ended.
                stop-reason (get-in data [:message :stop_reason])
                ;; Per-message usage. The authoritative totals arrive on
                ;; the final `result` frame — which a run cut by an
                ;; adaptive timeout never sees. Carrying each message's
                ;; usage lets the accumulator report what a cut run
                ;; consumed (2026-09-04 trap-bench series 9: two cut
                ;; implement turns logged `:tokens 0`).
                message-usage (parsed-usage (get-in data [:message :usage]))
                message-id (get-in data [:message :id])
                cli-written? (= cli-written-model (get-in data [:message :model]))
                with-usage (fn [parsed]
                             (cond-> parsed
                               (seq message-usage) (assoc :message-usage message-usage)
                               (and (seq message-usage) message-id) (assoc :message-id message-id)
                               (seq (:llm/invalid-usage-fields (meta message-usage)))
                               (vary-meta assoc :llm/message-usage message-usage :llm/message-id message-id)))]
            (cond
              (seq tool-names)
              (let [first-tool (first tool-blocks)]
                (cond-> (with-usage {:delta (or text "") :done? false
                                     :tool-use true :tool-names tool-names})
                  stop-reason               (assoc :stop-reason stop-reason)
                  ;; Additive: :tool-call-id and :tool-input from the first
                  ;; tool_use block. Present only when the fields are
                  ;; non-nil so existing consumers that check for key
                  ;; presence see no change on stripped blocks.
                  (:id first-tool)          (assoc :tool-call-id (:id first-tool))
                  (some? (:input first-tool)) (assoc :tool-input (:input first-tool))))

              (not (str/blank? text))
              (cond-> (with-usage {:delta text :done? false})
                stop-reason (assoc :stop-reason stop-reason)
                cli-written? (assoc :cli-text text))

              ;; No text + no tool calls — still carry stop-reason if
              ;; present so "empty turn" shows a reason.
              stop-reason
              (with-usage {:delta "" :done? false :stop-reason stop-reason})))

          ;; Legacy format support
          "stream_event"
          (when-let [delta-text (get-in data [:event :delta :text])]
            {:delta delta-text :done? false})

          "result"
          (let [usage (parsed-usage (or (:usage data)
                                        (get-in data [:result :usage])))
                stop-reason (result-stop-reason data)
                ;; An error result (a --max-turns cut) has no `result` text;
                ;; its `errors` say why the run ended.
                errors (filterv string? (:errors data))]
            (cond-> {:delta "" :done? true
                     :final-content (:result data)
                     :cost-usd (:total_cost_usd data)}
              (seq usage) (assoc :usage usage)
              (seq (:llm/invalid-usage-fields (meta usage))) (vary-meta assoc :llm/final-usage usage)
              (seq errors) (assoc :errors errors)
              (:session_id data) (assoc :session-id (:session_id data))
              (:num_turns data)  (assoc :num-turns (:num_turns data))
              ;; Claude Code surfaces a top-level stop_reason on the
              ;; final result event too — prefer it over the per-message
              ;; stop_reason when both are present.
              stop-reason (assoc :stop-reason stop-reason)))

          ;; User messages contain tool_result content blocks — emitted by
          ;; the CLI when tool output is fed back to the model. Surface a
          ;; :tool-result chunk so downstream subscribers can observe both
          ;; the invocation (:tool-use) and the outcome (:tool-result).
          ;; "user" frames without tool_result (e.g. plain echo) fall
          ;; through to a heartbeat — same shape the case-default would
          ;; have produced before "user" was a recognised type.
          "user"
          (let [content-blocks (get-in data [:message :content])
                tool-result-blocks (when (sequential? content-blocks)
                                     (filter (fn [b] (= "tool_result" (:type b)))
                                             content-blocks))]
            (if (seq tool-result-blocks)
              (let [block       (first tool-result-blocks)
                    raw-content (:content block)
                    tool-output (cond
                                  (string? raw-content)     raw-content
                                  ;; Array of content blocks — join text parts
                                  (sequential? raw-content) (->> raw-content
                                                                 (keep (fn [b]
                                                                         (when (= "text" (:type b))
                                                                           (:text b))))
                                                                 (str/join "\n"))
                                  (nil? raw-content)        ""
                                  :else                     (str raw-content))]
                {:delta        ""
                 :done?        false
                 :tool-result  true
                 :tool-call-id (:tool_use_id block)
                 :tool-output  tool-output
                 :tool-error?  (boolean (:is_error block))})
              {:delta "" :done? false :heartbeat true}))

          ;; Tool use events — capture tool name for diagnostics
          "tool_use"
          (let [tool-name (or (get-in data [:tool :name])
                              (get-in data [:name])
                              (:tool_name data))]
            {:delta "" :done? false :tool-use true
             :tool-name tool-name})

          ;; System init and rate-limit notifications carry no content,
          ;; but they ARE liveness signals from the CLI. While Claude is
          ;; thinking on a heavy first turn (Opus on a multi-thousand-
          ;; token planner prompt can take 30-60s before the first
          ;; assistant chunk), `rate_limit_event` is often the only
          ;; thing arriving on stdout. Treat both as heartbeats so the
          ;; adaptive timeout doesn't fire on a model that's actively
          ;; working — observed in the 2026-05-04 dogfood: 7 rate-limit
          ;; events + 1 system init in 60s, stagnation killed the run
          ;; with zero assistant output produced.
          ("system" "rate_limit_event")
          (cond-> {:delta "" :done? false :heartbeat true}
            (:session_id data) (assoc :announced-session-id (:session_id data)))

          ;; Any other unrecognised event type — emit a heartbeat so the
          ;; stream stays alive during tool-heavy phases
          {:delta "" :done? false :heartbeat true})))
    ;; JVM Errors stay fatal; anything else, ex-info included (`Object`),
    ;; is a line this parser could not handle.
    (catch Error fatal
      (throw fatal))
    (catch Object _
      (stream-parse-anomaly :claude line (:throwable &throw-context)))))

(defn ^{:stratum 1} stream-with-parser
  [stream-parser on-chunk progress-monitor accumulated-content accumulated-usage accumulated-cost accumulated-tools accumulated-session-id accumulated-stop-reason accumulated-turns]
  (fn [line]
    (when-let [parsed (stream-parser line)]
      ;; Per-message usage folds as it streams (see `fold-message-usage`)
      ;; so a run cut before its result frame still reports what it
      ;; consumed; the result frame's `:usage` then REPLACES those keys
      ;; with the backend's authoritative totals.
      (when-let [message-usage (:message-usage parsed)]
        (swap! accumulated-usage fold-message-usage (:message-id parsed) message-usage))
      (when-let [usage (:usage parsed)]
        (swap! accumulated-usage (fn [prev] (merge prev usage))))
      (when-let [cost (:cost-usd parsed)]
        (reset! accumulated-cost cost))
      (when-let [session-id (:session-id parsed)]
        (reset! accumulated-session-id session-id))
      (when-let [sr (:stop-reason parsed)]
        (reset! accumulated-stop-reason sr))
      ;; Claude surfaces num_turns as an absolute count on the result event.
      (when-let [nt (:num-turns parsed)]
        (reset! accumulated-turns nt))
      ;; Claude may surface the final assistant text only on the terminal
      ;; result event. Preserve previously streamed content when present,
      ;; but recover result-only output when no assistant delta arrived.
      (when-let [final-content (:final-content parsed)]
        (when (and (string? final-content)
                   (str/blank? @accumulated-content)
                   (not (str/blank? final-content)))
          (reset! accumulated-content final-content)))
      ;; Codex signals each completed turn via :increment-turns rather than
      ;; emitting an absolute count — bump the accumulator on each one.
      (when (:increment-turns parsed)
        (swap! accumulated-turns (fnil inc 0)))
      (if (or (:tool-use parsed) (:tool-result parsed) (:heartbeat parsed))
        ;; Tool-use, tool-result, and heartbeat events: track tool names and
        ;; fire on-chunk without appending anything to accumulated-content.
        (do
          (when-let [tool-name (:tool-name parsed)]
            (swap! accumulated-tools conj tool-name))
          (when-let [tool-names (:tool-names parsed)]
            (swap! accumulated-tools into tool-names))
          (record-parsed-progress! progress-monitor parsed accumulated-content)
          (on-chunk (assoc parsed :content @accumulated-content)))
        ;; Normal text deltas
        (when-let [delta (:delta parsed)]
          (swap! accumulated-content str delta)
          (record-parsed-progress! progress-monitor parsed accumulated-content)
          (on-chunk (assoc parsed :content @accumulated-content)))))))

(defn ^{:stratum 1} parse-jsonl-output
  "Read the buffered output of a backend that writes JSONL events even
   when not streaming (`:buffered-output :jsonl`: Codex's `exec --json`,
   and Claude's `--output-format json`, whose one line is the run's result
   object). Each line goes through the backend's `stream-parser`, as on the
   streaming path. Read as plain text instead, the answer was the raw
   event stream and the reported usage was lost.

   - The answer is the text of the agent's content deltas, or, when there
     are none, the result frame's text (`:final-content`), as on the
     streaming path. Error events (`:error? true`) and a result frame's
     `:errors` are kept apart: a top-level error notification followed by
     an answer does not corrupt the answer, and the error text is the
     message when there is no answer or the call failed.
   - An answer that is the CLI's rate-limit notice (`rate-limited?`) is a
     rate-limit error, as on the streaming path.
   - The usage keeps only numeric counts. Usage without both input and
     output counts, or none at all, is `:usage-unavailable? true`.
   - The last reported `:stop-reason` and the turn count (absolute
     `:num-turns`, else one per `:increment-turns`) are kept, so a
     truncated turn still reads as truncated.
   - Native tool items are `:tools-called`.
   - Lines the parser could not parse are reported, bounded, as
     `:stream-parse-anomalies`, as on the streaming path."
  [stream-parser output exit-code stderr]
  (let [signals (keep stream-parser (str/split-lines (or output "")))
        parse-anomalies (reduce record-parse-anomaly {} (filter anomaly/anomaly? signals))
        parsed (remove anomaly/anomaly? signals)
        delta-text (fn [events] (->> events (keep :delta) (apply str) str/trim))
        streamed-text (delta-text (remove #(or (:tool-use %) (:tool-result %) (:heartbeat %) (:error? %))
                                          parsed))
        result-text (some #(when (and (string? %) (not (str/blank? %))) %)
                          (keep :final-content parsed))
        text (if (and (str/blank? streamed-text) result-text)
               (str/trim result-text)
               streamed-text)
        error-text (->> (mapcat :errors parsed)
                        (cons (delta-text (filter :error? parsed)))
                        (map str/trim)
                        (remove str/blank?)
                        (str/join "\n"))
        usage (some->> (keep :usage parsed)
                       seq
                       (reduce merge)
                       (into {} (filter (comp number? val)))
                       not-empty)
        complete-usage? (and (number? (:input-tokens usage)) (number? (:output-tokens usage)))
        cost (last (keep :cost-usd parsed))
        stop-reason (last (keep :stop-reason parsed))
        turn-count (count (filter :increment-turns parsed))
        num-turns (or (last (keep :num-turns parsed)) (when (pos? turn-count) turn-count))
        tools (vec (keep :tool-name parsed))
        response (cond
                   ;; All blank: "" lets error-response fall back to stderr,
                   ;; and an exec-fn result without :err does not throw.
                   (not (zero? exit-code))
                   (error-response (or (first (remove str/blank? [error-text text output])) "")
                                   exit-code stderr)

                   (and (str/blank? text) (not (str/blank? error-text)))
                   (error-response error-text exit-code stderr)

                   (str/blank? text)
                   (responses/llm-error :anomalies.agent/llm-error "empty_success_output"
                                        (msg/t :cli-output.system/empty-success-output)
                                        {:exit-code exit-code :stderr stderr :stdout output})

                   (rate-limited? text)
                   (responses/llm-error :anomalies.agent/rate-limited "rate_limit"
                                        (msg/t :cli-output.system/claude-rate-limited {:notice text})
                                        {:exit-code exit-code :stdout output})

                   :else
                   (responses/llm-success text {:exit-code exit-code :usage usage}))]
    (cond-> response
      (and usage (not (:success response)))
      (assoc :usage usage
             :tokens (+ (get usage :input-tokens 0) (get usage :output-tokens 0)))
      (and (not complete-usage?) (not (str/blank? output)))
      (assoc :usage-unavailable? true)
      (number? cost) (assoc :cost-usd cost)
      stop-reason (assoc :stop-reason stop-reason)
      num-turns (assoc :num-turns num-turns)
      (seq tools) (assoc :tools-called tools)
      (seq parse-anomalies) (assoc :stream-parse-anomalies parse-anomalies)
      (seq stderr) (assoc :stderr stderr))))

(defn ^{:stratum 1} success-response
  ([output exit-code]
   (success-response output exit-code nil))
  ([output exit-code stderr]
  (let [trimmed (str/trim output)]
    (cond
      (str/blank? trimmed)
      (responses/llm-error :anomalies.agent/llm-error "empty_success_output"
                 (msg/t :cli-output.system/empty-success-output)
                 {:exit-code exit-code :stderr stderr :stdout output})

      (rate-limited? trimmed)
      (responses/llm-error :anomalies.agent/rate-limited "rate_limit"
                 (msg/t :cli-output.system/claude-rate-limited {:notice trimmed})
                 {:exit-code exit-code :stdout output})

      :else
      (cond-> (responses/llm-success trimmed {:exit-code exit-code})
        (seq stderr) (assoc :stderr stderr))))))

(defn ^{:stratum 1} streaming-success-response
  "Build a streaming success response with diagnostic metadata.

   Diagnostic fields added to the response map:
   - :stop-reason          — why the model stopped (\"end_turn\", \"max_turns\", etc.)
   - :num-turns            — number of conversation turns consumed
   - :tool-call-count      — total number of tool invocations during the run
   - :final-message-preview — last 500 chars of accumulated content (post-mortem aid)

   `cli-text` is the text of the last message the CLI wrote itself
   (`:cli-text` from the stream parser), checked for the rate-limit notice
   on its own: a notice that follows earlier answer text is too long,
   together with it, to read as one. Only CLI-written text is checked, so
   a model's own short answer or a streamed fragment never is."
  ([content exit-code usage cost-usd stop-reason num-turns tool-call-count final-message-preview stderr]
   (streaming-success-response content exit-code usage cost-usd stop-reason num-turns
                               tool-call-count final-message-preview stderr nil))
  ([content exit-code usage cost-usd stop-reason num-turns tool-call-count final-message-preview stderr
    cli-text]
   (if-let [notice (first (filter rate-limited? [content cli-text]))]
     ;; The run may have worked before the notice: the usage and cost it
     ;; reported are kept, as on any failed streaming call.
     (cond-> (responses/llm-error :anomalies.agent/rate-limited "rate_limit"
                                  (msg/t :cli-output.system/claude-rate-limited
                                         {:notice (str/trim notice)})
                                  {:exit-code exit-code :stdout content
                                   :stop-reason stop-reason :num-turns num-turns})
       (some? usage) (assoc :usage usage
                            ;; `or`, not a get default: a count can be nil.
                            :tokens (+ (or (:input-tokens usage) 0)
                                       (or (:output-tokens usage) 0)))
       cost-usd      (assoc :cost-usd cost-usd))
     (cond-> (responses/llm-success content {:exit-code exit-code :usage usage})
       cost-usd                    (assoc :cost-usd cost-usd)
       stop-reason                 (assoc :stop-reason stop-reason)
       num-turns                   (assoc :num-turns num-turns)
       (some? tool-call-count)     (assoc :tool-call-count tool-call-count)
       (seq final-message-preview) (assoc :final-message-preview final-message-preview)
       (seq stderr)                (assoc :stderr stderr)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} log-streaming-result
  "Log the outcome of a streamed run. A cut run (any adaptive timeout)
   logs at warn with the elapsed time, the ceiling it hit, and the number
   of tool calls the model had already made — the 2026-09-04 trap-bench
   series 9 run (`baseline-trap-a-ry1`) hit the 10-minute `:max-total`
   ceiling twice mid-write and nothing in the run log said so."
  [logger timeout-info content-length tool-call-count]
  (when logger
    (if timeout-info
      (log/warn logger :system :agent/streaming-timeout
                {:message (:message timeout-info)
                 :data (cond-> {:type (:type timeout-info)
                                :terminated-by (terminated-by timeout-info)
                                :elapsed-ms (:elapsed-ms timeout-info)
                                :tool-call-count tool-call-count
                                :stats (:stats timeout-info)}
                         (:max-ms timeout-info)
                         (assoc :max-ms (:max-ms timeout-info)))})
      (log/debug logger :system :agent/streaming-complete
                 {:data {:response-length content-length}}))))

(defn ^{:stratum 2} streaming-error-response
  "Build a streaming error response with diagnostic metadata.

   Diagnostic fields added to the response map (alongside :success/:error/:anomaly):
   - :stop-reason          — last observed stop reason before failure
   - :num-turns            — number of conversation turns consumed
   - :tool-call-count      — total number of tool invocations during the run
   - :final-message-preview — last 500 chars of accumulated content (post-mortem aid)

   `usage` + `context-window` drive context-overflow classification (N12 §4);
   optional — the 9-arity form skips it (for callers without them). When
   `usage` is present it is also carried on the response as `:usage` /
   `:tokens` (same shape `llm-success` emits) so a run that was cut still
   reports the tokens it consumed.

   `:llm/terminated-by` is set whenever `timeout-info` carries a known
   adaptive-timeout type (see `terminated-by`) — `:max-total` for the
   hard ceiling — so roles can refuse to promote partial work from a run
   the client cut, instead of treating it like a model that finished."
  ([content exit-code err-result raw-stdout timeout-info stop-reason num-turns
    tool-call-count final-message-preview]
   (streaming-error-response content exit-code err-result raw-stdout timeout-info
                             stop-reason num-turns tool-call-count
                             final-message-preview nil nil))
  ([content exit-code err-result raw-stdout timeout-info stop-reason num-turns
    tool-call-count final-message-preview usage context-window]
   (let [error-message (or (not-empty (str/trim (or err-result "")))
                           (when-not (str/blank? content) content)
                           (not-empty (str/trim (or raw-stdout "")))
                           (msg/t :streaming-error.system/no-output))
         category (if timeout-info :anomalies/timeout :anomalies.agent/llm-error)
         error-type (cond
                      timeout-info "adaptive_timeout"
                      (prompts/context-overflow-by-usage? usage context-window) prompts/context-overflow-error-type
                      :else "cli_error")]
     (cond-> (responses/llm-error category error-type (str/trim error-message)
                        {:exit-code exit-code
                         :stderr err-result
                         :stdout content
                         :raw-stdout raw-stdout
                         :timeout timeout-info})
       (terminated-by timeout-info) (assoc :llm/terminated-by (terminated-by timeout-info))
       (some? usage)               (assoc :usage usage
                                          ;; `or`, not a get default: a missing
                                          ;; Codex count stays as nil.
                                          :tokens (+ (or (:input-tokens usage) 0)
                                                     (or (:output-tokens usage) 0)))
       stop-reason                 (assoc :stop-reason stop-reason)
       num-turns                   (assoc :num-turns num-turns)
       (some? tool-call-count)     (assoc :tool-call-count tool-call-count)
       (seq final-message-preview) (assoc :final-message-preview final-message-preview)))))

(defn ^{:stratum 2} parse-cli-output
  ([output exit-code]
   (parse-cli-output output exit-code nil))
  ([output exit-code stderr]
   (if (zero? exit-code)
     (success-response output exit-code stderr)
     (error-response output exit-code stderr))))
