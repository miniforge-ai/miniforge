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
(ns ai.miniforge.agent.reviewer.session
  "One reviewer LLM call inside a read-only artifact session: reads go
   through the MCP context cache, and every native mutation tool is off."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private reviewer-disallowed-tools
  "Native tools the reviewer MUST NOT call. Forces reads onto the MCP context
   cache (context_read/grep/glob) — same mechanism as planner/implementer/
   tester — and blocks ALL mutation: the reviewer inspects, it never writes.
   Read/Grep/Glob/LS/Agent → use the cached read tools; Write/Edit/MultiEdit/
   Bash → off entirely. With cached reads it can check reachability (callers,
   related files) without native exploration or modifying anything."
  ["Read" "Grep" "Glob" "LS" "Agent" "Bash" "Write" "Edit" "MultiEdit"])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke-reviewer-session
  "Read-only session body for the reviewer: force the MCP-read tools, build the
   chat opts (base-opts + session MCP opts + the disallow-list + worktree cwd),
   and call the LLM. Returns the LLM response, or Cursor's refusal
   (`artifact-session/cursor-allowlist-refusal`). Run via `with-readonly-session`
   so reads go through the context cache and nothing is written."
  [session llm-client user-prompt on-chunk base-opts budget-usd max-turns]
  (let [refusal (artifact-session/cursor-allowlist-refusal
                 session llm-client reviewer-disallowed-tools)
        opts (cond-> (merge base-opts
                            (assoc (artifact-session/session->mcp-opts session budget-usd max-turns)
                                   :disallowed-tools reviewer-disallowed-tools))
               ;; Thread the worktree cwd like the other roles — CWD-dependent
               ;; backends (e.g. Cursor's project-scoped .cursor/*) need it to
               ;; read the session's permission allowlist and the right repo root.
               (:workdir session) (assoc :workdir (:workdir session)))]
    (cond
      refusal  refusal
      on-chunk (llm/chat-stream llm-client user-prompt on-chunk opts)
      :else    (llm/chat llm-client user-prompt opts))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke-reviewer-with-system
  [context llm-client user-prompt on-chunk system-prompt monitor
   budget-usd max-turns]
  (let [base-opts (cond-> {:system system-prompt
                           :max-turns max-turns}
                    monitor (assoc :progress-monitor monitor))]
    (artifact-session/with-readonly-session
     context
     #(invoke-reviewer-session % llm-client user-prompt on-chunk
                               base-opts budget-usd max-turns))))
