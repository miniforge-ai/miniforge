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
(ns ai.miniforge.agent.claude-session-integration-test
  "A host session's Claude context server reads the session's worktree
   when it has one, as Codex's does. Starting a session takes over 100 ms,
   so these run with the integration tests."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.mcp-context-server.context-cache :as context-cache]
   [ai.miniforge.mcp-context-server.main :as server-main]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} claude-read
  "What `path` reads as through the context server in the Claude MCP config
   `written` wrote, parsed as the server parses its arguments."
  [written path]
  (let [args (get-in (json/parse-string (slurp (:mcp-config-path written)))
                     ["mcpServers" "context" "args"])
        {:keys [artifact-dir source-root workdir]} (server-main/parse-args args)]
    (try
      (context-cache/load-cache! artifact-dir source-root)
      (context-cache/set-workdir! workdir)
      (get-in (context-cache/handle-context-read {"path" path}) [:content 0 :text])
      (finally (context-cache/reset-state!)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-in-session
  "What notes.txt reads as through Claude's context server in a host
   session of `role` opened with `opts`."
  [role opts]
  (let [written (session/write-mcp-config! (assoc (session/create-session! opts) :role role))]
    (try
      (claude-read written "notes.txt")
      (finally (session/cleanup-session! written)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-claude-reads-the-worktree-it-works-in
  (let [source (str (fs/create-temp-dir)) worktree (str (fs/create-temp-dir))]
    (spit (str source "/notes.txt") "before the work")
    (spit (str worktree "/notes.txt") "after the work")
    (try
      (doseq [role [:implementer :reviewer]]
        (testing (str "given a " (name role) " session whose source root is not its worktree → Claude reads the worktree")
          (is (= "after the work" (read-in-session role {:workdir worktree :source-root source})))))
      (testing "given a session with no worktree → Claude reads the source root"
        (is (= "before the work" (read-in-session :implementer {:source-root source}))))
      (finally (run! fs/delete-tree [source worktree])))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
