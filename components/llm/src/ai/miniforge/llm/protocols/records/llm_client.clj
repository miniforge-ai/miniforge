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
(ns ai.miniforge.llm.protocols.records.llm-client
  "Record that implements LLMClient protocol.

   CLIClient - LLM client using CLI backends (claude, cursor, etc.)"
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface.protocols.llm-client :as p]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.governed :as governed]
   [ai.miniforge.llm.usage-ledger :as usage-ledger]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} CLIClient [config logger exec-fn stream-exec-fn usage-ledger]
  p/LLMClient
  ;; Every call is added to the client's usage ledger, if any; one that
  ;; throws is added as a call whose usage is unknown. The ledger wraps
  ;; the backend call, not the system-prompt file: a failed file write
  ;; starts no CLI and spends nothing. A streaming call gets the ledger's
  ;; per-call recorder on the client: it records each backend invocation
  ;; itself, before its final callback, which may throw. A governed
  ;; client's call that would start the agent CLI on the host is refused
  ;; before any of that (`governed/host-exec-refusal`).
  (complete* [this request]
    (or (governed/host-exec-refusal this false)
        (impl/call-with-system-prompt
         this request
         (fn [req] (usage-ledger/record-call! usage-ledger (fn [_] (impl/complete-impl this req)))))))

  (complete-stream* [this request on-chunk]
    (or (governed/host-exec-refusal this true)
        (impl/call-with-system-prompt
         this request
         (fn [req]
           (usage-ledger/record-call!
            usage-ledger
            (fn [record-own!]
              (impl/complete-stream-impl (assoc this :usage-ledger/record-own! record-own!)
                                         req on-chunk)))))))

  (get-config [this]
    (impl/get-config-impl this)))

;------------------------------------------------------------------------------ Layer 1

;; Factory functions
(defn ^{:stratum 1} create-client
  "Create a new LLM client.

   Options:
   - :backend - Backend keyword - default :codex. CLI backends:
                :opencode, :codex, :claude, :cursor, :echo. HTTP
                backends: :ollama, :anthropic-api, :openai-api,
                :gemini-api, :openai-compat, :openrouter.
   - :model   - Optional model id passed through to the backend
   - :api-key - Optional API key for the direct HTTP providers;
                falls back to the backend's :api-key-env variable
   - :num-ctx - Optional context-window size for the Ollama backend;
                without it Ollama applies its own small default and
                silently truncates long prompts
   - :base-url - Optional endpoint override for the :openai-compat
                backend (LM Studio, llama.cpp server, vLLM, ...);
                falls back to the backend's :base-url-env variable,
                then its default endpoint
   - :isolated? - Optional; true keeps every call off the operator's
                Claude Code setup (no built-in tools, user settings,
                hooks, plugins, or skills). For single-turn completions
                that need no tools; claude backend only. A claude call
                outside an artifact session is isolated without it.
   - :network-access? - Optional boolean; true lets the commands the
                Codex agent runs in its workspace-write sandbox reach
                the network (`-c sandbox_workspace_write.network_access=true`).
                codex backend only: a non-boolean value, or true on
                another backend, throws an :anomalies/incorrect anomaly.
                The caller decides whether a run may have it; the CLI
                allows it for local runs only.
   - :usage-ledger - Optional ledger (`llm/create-usage-ledger`); every
                call this client completes adds its usage to it
   - :logger  - Optional logger for request/response logging
   - :exec-fn - Optional execution function override (for testing)

   When the user config requires governed execution
   ([:execution :require-governed?]), the client is marked with
   :require-governed? and refuses any call that would start its agent CLI
   on this host (`governed/host-exec-refusal`), whatever command made it.

   Example:
     (create-client)  ; uses codex CLI
     (create-client {:backend :opencode})
     (create-client {:backend :cursor})
     (create-client {:backend :claude :logger my-logger})
     (create-client {:backend :anthropic-api :model \"claude-opus-4-8\"})"
  ([] (create-client {}))
  ([{:keys [backend logger exec-fn stream-exec-fn model api-key num-ctx
            base-url isolated? network-access? usage-ledger]
     :or {backend :codex}}]
   (when-not (contains? impl/backends backend)
     (response/throw-anomaly! :anomalies/incorrect
                             (str "Unknown backend: " backend)
                             {:backend backend
                              :available (keys impl/backends)}))
   (when-not (or (not network-access?)
                 (and (true? network-access?) (= :codex backend)))
     (response/throw-anomaly! :anomalies/incorrect
                             (msg/t :client/network-access-invalid
                                    {:value (pr-str network-access?)
                                     :backend (pr-str backend)})
                             {:backend backend
                              :network-access? network-access?}))
   (->CLIClient (cond-> {:backend backend}
                  model (assoc :model model)
                  api-key (assoc :api-key api-key)
                  num-ctx (assoc :num-ctx num-ctx)
                  base-url (assoc :base-url base-url)
                  isolated? (assoc :isolated? true)
                  network-access? (assoc :network-access? true)
                  (config/user-config-requires-governed?) (assoc :require-governed? true))
                logger
                ;; Normalize so 1-arity user-supplied exec-fns keep
                ;; working when the impl invokes 2-arity (the
                ;; :prompt-via :stdin path on the claude backend).
                (impl/normalize-exec-fn (or exec-fn impl/default-exec-fn))
                stream-exec-fn
                usage-ledger)))
