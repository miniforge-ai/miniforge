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
(ns ai.miniforge.agent.context-read-root-integration-test
  "Every context server a host session configures reads the session's
   worktree when it has one: Claude's mcp-config.json, Codex's command line
   and its .codex/config.toml, and Cursor's .cursor/mcp.json. Its reads and
   its ripgrep fallback then see what context_write wrote. Starting a
   session takes over 100 ms, so these run with the integration tests."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.mcp-context-server.context-cache :as context-cache]
   [ai.miniforge.mcp-context-server.main :as server-main]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} text-of
  "The text of a context server tool's response."
  [response]
  (get-in response [:content 0 :text]))

(defn- ^{:stratum 0} through-server
  "`(use-server)` run against a context server started with `args`, parsed
   as the server parses its arguments."
  [args use-server]
  (let [{:keys [artifact-dir source-root workdir]} (server-main/parse-args args)]
    (try
      (context-cache/load-cache! artifact-dir source-root)
      (context-cache/set-workdir! workdir)
      (use-server)
      (finally (context-cache/reset-state!)))))

(defn- ^{:stratum 0} server-args
  "The context server args each backend gets from `written`, a session
   after `write-mcp-config!`. Codex's file args are those of the
   [mcp_servers.artifact] block, the one block a fresh config holds."
  [written]
  (let [config-root (:config-root written)
        codex-toml (slurp (str config-root "/.codex/config.toml"))]
    {:claude (get-in (json/parse-string (slurp (:mcp-config-path written)))
                     ["mcpServers" "context" "args"])
     :codex-command-line (get-in written [:supervision :codex :context-server :args])
     :codex-file (json/parse-string
                  (second (re-find #"(?m)^\[mcp_servers\.artifact\]\n(?:.*\n)*?args = (.*)$" codex-toml)))
     :cursor-file (get-in (json/parse-string (slurp (str config-root "/.cursor/mcp.json")))
                          ["mcpServers" "artifact" "args"])}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-notes
  "What notes.txt reads as through the server."
  []
  (text-of (context-cache/handle-context-read {"path" "notes.txt"})))

(defn- ^{:stratum 1} change-then-look
  "What the server shows after `(change!)` makes notes.txt say \"after the
   edit\": what it reads as by a name the session has not used, whether a
   grep for \"work\" still finds the replaced text, and whether a grep of
   the whole tree finds the new text. Both greps miss the cache and run
   ripgrep in the server's read root."
  [change!]
  (change!)
  {:reads (text-of (context-cache/handle-context-read {"path" "./notes.txt"}))
   :finds-the-replaced-text? (str/includes? (text-of (context-cache/handle-context-grep {"pattern" "work"})) "the work")
   :finds-the-new-text? (str/includes? (text-of (context-cache/handle-context-grep {"pattern" "edit" "path" "."}))
                                       "after the edit")})

(defn- ^{:stratum 1} through-each-server
  "`(use-server)` run through each backend's context server in a host
   session of `role` opened with `opts`, by backend."
  [role opts use-server]
  (let [written (session/write-mcp-config! (assoc (session/create-session! opts) :role role))]
    (try
      (update-vals (server-args written) #(through-server % use-server))
      (finally (session/cleanup-session! written)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-backend-reads-the-worktree-it-works-in
  (let [source (str (fs/create-temp-dir)) worktree (str (fs/create-temp-dir))]
    (spit (str source "/notes.txt") "before the work")
    (spit (str worktree "/notes.txt") "after the work")
    (try
      (doseq [role [:implementer :reviewer]]
        (testing (str "given a " (name role) " session whose source root is not its worktree → every backend reads the worktree")
          (is (= {:claude "after the work" :codex-command-line "after the work"
                  :codex-file "after the work" :cursor-file "after the work"}
                 (through-each-server role {:workdir worktree :source-root source} read-notes)))))
      (testing "given a session with no worktree → every backend reads the source root"
        (is (= {:claude "before the work" :codex-command-line "before the work"
                :codex-file "before the work" :cursor-file "before the work"}
               (through-each-server :implementer {:source-root source} read-notes))))
      (finally (run! fs/delete-tree [source worktree])))))

(deftest ^{:stratum 2} test-a-look-after-a-change-sees-the-change
  (let [source (str (fs/create-temp-dir)) worktree (str (fs/create-temp-dir))
        change {"context_write" #(context-cache/handle-context-write
                                  {"path" "notes.txt" "content" "after the edit"})
                "context_edit"  #(context-cache/handle-context-edit
                                  {"path" "notes.txt" "old_string" "work" "new_string" "edit"})}]
    (spit (str source "/notes.txt") "before the work")
    (try
      (doseq [[tool change!] change]
        (testing (str "given a worktree session's " tool " → every backend reads and finds the new text, and none finds the replaced text")
          (let [sees-the-change {:reads "after the edit" :finds-the-replaced-text? false :finds-the-new-text? true}]
            (is (= {:claude sees-the-change :codex-command-line sees-the-change
                    :codex-file sees-the-change :cursor-file sees-the-change}
                   (through-each-server :implementer {:workdir worktree :source-root source}
                                        (fn []
                                          (spit (str worktree "/notes.txt") "after the work")
                                          (change-then-look change!))))))))
      (finally (run! fs/delete-tree [source worktree])))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
