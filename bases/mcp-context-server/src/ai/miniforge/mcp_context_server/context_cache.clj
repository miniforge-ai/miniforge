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
(ns ai.miniforge.mcp-context-server.context-cache
  "Read-through context cache for MCP file exploration tools.

   Provides context_read, context_grep, and context_glob tool handlers that
   serve content from a pre-loaded cache (instant) with filesystem fallback,
   and context_write and context_edit, which change files in the worktree.
   Cache misses are recorded for meta-loop learning.

   This namespace holds the tool handlers and their MCP response helpers.
   The rest lives in the `context-cache.*` namespaces: `text` (token
   estimation, line slicing, glob matching, grep over one file), `state`
   (the cache atom, roots, recording and flushing misses, reads and
   answers, saving the cache file), `read-write` (read-through, loading
   the cache, write paths), `protected` (the paths no write may change) and
   `search` (grep and glob with shell fallbacks). The aliases in Layer 0 keep the moved definitions' names
   here for callers."
  (:require [ai.miniforge.mcp-context-server.context-cache.protected :as protected]
            [ai.miniforge.mcp-context-server.context-cache.read-write :as read-write]
            [ai.miniforge.mcp-context-server.context-cache.search :as search]
            [ai.miniforge.mcp-context-server.context-cache.state :as state]
            [ai.miniforge.mcp-context-server.context-cache.text :as text]
            [ai.miniforge.mcp-context-server.messages :as msg]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; MCP response helpers
(defn- ^{:stratum 0} text-response
  "Wrap a string in the MCP tool response shape."
  [text]
  {:content [{:type "text" :text text}]})

(defn- ^{:stratum 0} error-response
  "Wrap an error message in the MCP tool error shape."
  [text]
  {:content [{:type "text" :text text}] :isError true})

;; Aliases: the moved definitions keep their context-cache names for
;; callers. `cache-state` is the same atom as `state/cache-state`.
(def ^{:stratum 0} apply-offset-limit
  "Alias of `text/apply-offset-limit`."
  text/apply-offset-limit)

(def ^{:stratum 0} cache-state
  state/cache-state)

(def ^{:stratum 0} estimate-tokens
  "Alias of `text/estimate-tokens`."
  text/estimate-tokens)

(def ^{:stratum 0} filter-cached-files
  "Alias of `search/filter-cached-files`."
  search/filter-cached-files)

(def ^{:stratum 0} flush-answers!
  "Alias of `state/flush-answers!`."
  state/flush-answers!)

(def ^{:stratum 0} flush-misses!
  "Alias of `state/flush-misses!`."
  state/flush-misses!)

(def ^{:stratum 0} flush-reads!
  "Alias of `state/flush-reads!`."
  state/flush-reads!)

(def ^{:stratum 0} format-grep-results
  "Alias of `text/format-grep-results`."
  text/format-grep-results)

(def ^{:stratum 0} glob-matches?
  "Alias of `text/glob-matches?`."
  text/glob-matches?)

(def ^{:stratum 0} grep-file
  "Alias of `text/grep-file`."
  text/grep-file)

(def ^{:stratum 0} load-cache!
  "Alias of `read-write/load-cache!`."
  read-write/load-cache!)

(def ^{:stratum 0} reset-state!
  "Alias of `state/reset-state!`."
  state/reset-state!)

(def ^{:stratum 0} save-cache!
  "Alias of `state/save-cache!`."
  state/save-cache!)

(def ^{:stratum 0} set-workdir!
  "Alias of `state/set-workdir!`."
  state/set-workdir!)

(defn- ^{:stratum 0} edited-content
  "The text of `target` with the one place `old` occurs replaced by `new`, as
   {:content text}, or {:refusal message} when it cannot be edited or `old`
   does not occur in it exactly once."
  [path ^java.io.File target old new]
  (let [file?   (.isFile target)
        content (when file? (read-write/utf-8-content target))
        matches (some-> content (text/count-occurrences old))]
    (cond
      (not file?)     {:refusal (msg/t :context/edit-missing {:path path})}
      (nil? content)  {:refusal (msg/t :context/edit-not-utf-8 {:path path})}
      (zero? matches) {:refusal (msg/t :context/edit-no-match {:path path})}
      (< 1 matches)   {:refusal (msg/t :context/edit-ambiguous {:path path :count matches})}
      :else           {:content (str/replace content old new)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} grep-response
  "Build MCP response from a grep's {:matches :total}: the formatted
   matches, and a line saying how many there were when not all are shown,
   or a no-matches message when there are none."
  [{:keys [matches total]}]
  (text-response
    (cond
      (empty? matches)
      (msg/t :context/no-grep-matches)

      (< (count matches) total)
      (str (text/format-grep-results matches) "\n"
           (msg/t :context/grep-matches-capped {:shown (count matches) :total total}))

      :else
      (text/format-grep-results matches))))

;; `handle-submit` (the artifact.edn metadata channel) removed: the artifact is
;; the worktree/container diff (promotion); the curator derives the summary.
;; Models ignored the opt-in submit tool anyway. See artifact_session/mcp-tools.
(defn ^{:stratum 1} handle-answer-peg
  "Handler for the answer_peg MCP tool — the explicit half of the Codex
   §7.7 answer channel. Lives here, not in codex-tool: recording is
   session-state bookkeeping (like reads and misses), and it must not
   require a configured codex — an answer given against an unreadable
   codex is still an observation."
  [params]
  (let [peg-id (get params "peg_id")
        answer (get params "answer")
        basis  (get params "basis")]
    (state/record-answer! peg-id answer basis)
    (text-response (msg/t :codex/answer-recorded
                          {:peg-id peg-id :answer answer}))))

(defn ^{:stratum 1} handle-context-glob
  "Handler for context_glob MCP tool."
  [params]
  (let [matches (search/glob-with-union (get params "pattern"))]
    (text-response
      (if (seq matches)
        (str/join "\n" matches)
        (msg/t :context/no-glob-matches)))))

(defn- ^{:stratum 1} with-write-target
  "Call `f` with the file `path` names in the worktree (write-root) and return
   its response. A path that leads out of the worktree is refused, and so are
   git metadata, the config files the tool policy protects
   (`protected/protected?`) and a file with other hard links. An exception, from
   those checks or from `f`, becomes an error response."
  [path f]
  (let [target (read-write/resolve-write-path path)]
    (if (read-write/within-write-root? target)
      (try
        (cond
          (protected/protected? (state/write-root) target)
          (error-response (msg/t :context/write-protected {:path path}))

          (read-write/hard-linked? target)
          (error-response (msg/t :context/write-hard-linked {:path path}))

          :else (f (io/file target)))
        (catch Exception e
          (error-response (msg/t :context/write-failed
                                 {:path path :error (ex-message e)}))))
      (error-response (msg/t :context/write-unsafe {:path path})))))

;; Tool handler functions (compose Layer 0 + Layer 1)
(defn ^{:stratum 1} handle-context-read
  "Handler for context_read MCP tool."
  [params]
  (let [path    (get params "path")
        offset  (get params "offset")
        limit   (get params "limit")
        content (read-write/read-through path)]
    (if content
      (text-response (text/apply-offset-limit content offset limit))
      (error-response (msg/t :context/read-error {:path path})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handle-context-write
  "Handler for the context_write MCP tool. Writes the full file content to the
   worktree (write-root) and refreshes the cache so a later context_read returns
   the new content. Agent-agnostic edit path — works for any MCP client and,
   unlike native Write/Edit, needs no prior native Read of the file. Paths are
   relative to the worktree; `with-write-target` says which are refused."
  [params]
  (let [path    (get params "path")
        content (get params "content")]
    (if (or (str/blank? path) (not (string? content)))
      (error-response (msg/t :context/write-error {:path (str path)}))
      (with-write-target path
        (fn [target]
          (read-write/write-through! path target content)
          (text-response (msg/t :context/write-ok
                                {:path path
                                 :bytes (alength (.getBytes ^String content "UTF-8"))})))))))

(defn ^{:stratum 2} handle-context-edit
  "Handler for the context_edit MCP tool. Replaces the one place `old_string`
   occurs in a file of the worktree with `new_string`, leaves every other byte
   of the file alone, and refreshes the cache as `handle-context-write` does.
   When `old_string` does not occur, or occurs more than once, nothing is
   written and the response says which."
  [params]
  (let [path (get params "path")
        old  (get params "old_string")
        new  (get params "new_string")]
    (if (or (str/blank? path) (not (string? old)) (= "" old)
            (not (string? new)) (= old new))
      (error-response (msg/t :context/edit-error {:path (str path)}))
      (with-write-target path
        (fn [target]
          (let [{:keys [content refusal]} (edited-content path target old new)]
            (if refusal
              (error-response refusal)
              (do (read-write/write-through! path target content)
                  (text-response (msg/t :context/edit-ok {:path path}))))))))))

(defn ^{:stratum 2} handle-context-grep
  "Handler for context_grep MCP tool."
  [params]
  (grep-response
    (search/grep-with-union (get params "pattern")
                            (get params "path")
                            (get params "glob"))))
