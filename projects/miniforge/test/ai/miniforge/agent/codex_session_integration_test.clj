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
(ns ai.miniforge.agent.codex-session-integration-test
  "An artifact session starts Codex with its role's grants and with the
   context server the session's other backends get, on the command line:
   Codex reads no project config that its user has not trusted. These take
   over 100 ms, so they run with the integration tests."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.mcp-context-server.context-cache :as context-cache]
   [ai.miniforge.mcp-context-server.main :as server-main]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} host-session
  "A host session of `role`, and the MCP config file it wrote, parsed."
  [role]
  (let [written (session/write-mcp-config! (assoc (session/create-session!) :role role))]
    (try
      [written (json/parse-string (slurp (:mcp-config-path written)))]
      (finally (session/cleanup-session! written)))))

(defn- ^{:stratum 0} recording-writer
  "A capsule's session-file writer that keeps the files it is given in
   `files` and answers as an executor does, with a directory outside the
   checkout."
  [files]
  (fn [_executor _env-id _session-id given]
    (reset! files given)
    {:ok? true :data {:dir "/run/miniforge-session/s-1"}}))

(defn- ^{:stratum 0} argv
  "What Codex is started with for a call `written` makes."
  [written]
  ((get-in llm/backends [:codex :args-fn]) (assoc (session/session->mcp-opts written 1.0 5) :prompt "p")))

(defn- ^{:stratum 0} setting
  "The value `args` give the context server's `name` setting."
  [args name]
  (let [prefix (str "mcp_servers.context." name "=")]
    (some #(when (str/starts-with? % prefix) (json/parse-string (subs % (count prefix)))) args)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} capsule-session
  "A capsule session of `role`, and the MCP config it wrote as a session
   file, parsed."
  [role]
  (let [files (atom nil)
        written (session/write-capsule-mcp-config!
                 {:write-session-files! (recording-writer files)
                  :executor :capsule :environment-id "env-1" :session-id "s-1"
                  :dir "/tmp/session" :workdir "/workspace" :role role})]
    [written (json/parse-string (get @files "mcp-config.json"))]))

(defn- ^{:stratum 1} codex-read
  "What `path` reads as through the context server a Codex call `written`
   makes starts with, parsed as the server parses its arguments."
  [written path]
  (let [{:keys [artifact-dir source-root workdir]} (server-main/parse-args (setting (argv written) "args"))]
    (try
      (context-cache/load-cache! artifact-dir source-root)
      (context-cache/set-workdir! workdir)
      (get-in (context-cache/handle-context-read {"path" path}) [:content 0 :text])
      (finally (context-cache/reset-state!)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} codex-starts-with-the-grants-of-the-role-test
  (doseq [[where open] {"host" host-session "capsule" capsule-session}]
    (testing (str where ": the reviewer has no shell, writes nothing, and reads through the context server")
      (let [[written config] (open :reviewer)
            args (argv written)]
        (is (some #{"--sandbox=read-only"} args))
        (is (some #{["--disable" "shell_tool"]} (partition 2 1 args)))
        (is (= (get-in config ["mcpServers" "context"]) {"command" (setting args "command") "args" (setting args "args")}))
        (is (contains? (set (setting args "enabled_tools")) "context_read"))
        (is (not-any? #{"context_write" "context_edit"} (setting args "enabled_tools")))
        (is (= ["MINIFORGE_CODEX_PATH" "MINIFORGE_HOME"] (setting args "env_vars")))))
    (testing (str where ": the implementer writes in its sandbox, not through the context server, and has a shell")
      (let [args (argv (first (open :implementer)))]
        (is (some #{"--sandbox=workspace-write"} args))
        (is (not-any? #{"shell_tool"} args))
        (is (contains? (set (setting args "enabled_tools")) "context_read"))
        (is (not-any? #{"context_write" "context_edit"} (setting args "enabled_tools")))))
    (testing (str where ": a session with no role gets no tool at all")
      (let [args (argv (first (open nil)))]
        (is (some #{"--sandbox=read-only"} args))
        (is (= [] (setting args "enabled_tools")))))))

(deftest ^{:stratum 2} codex-reads-the-worktree-it-works-in-test
  (testing "a host session whose source root is not its worktree: Codex reads the worktree"
    (let [source (str (fs/create-temp-dir)) worktree (str (fs/create-temp-dir))]
      (spit (str source "/notes.txt") "before the work")
      (spit (str worktree "/notes.txt") "after the work")
      (try
        (let [written (session/write-mcp-config!
                       (assoc (session/create-session! {:workdir worktree :source-root source}) :role :reviewer))]
          (try
            (is (= "after the work" (codex-read written "notes.txt")))
            (finally (session/cleanup-session! written))))
        (finally (run! fs/delete-tree [source worktree]))))))
