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
(ns ai.miniforge.lsp-mcp-bridge.client-config
  "lsp:setup's per-client MCP config: the miniforge-lsp server entry
   each client takes, where each client keeps its config, writing it,
   and a preview of all of them."
  (:require
   [ai.miniforge.lsp-mcp-bridge.config-file :as config-file]
   [ai.miniforge.lsp-mcp-bridge.config-io :as config-io]
   [ai.miniforge.lsp-mcp-bridge.installer :as installer]
   [ai.miniforge.lsp-mcp-bridge.toml :as toml]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} project-dir
  "Get the absolute project directory."
  []
  (System/getProperty "user.dir"))

(defn ^{:stratum 0} mcp-server-entry-claude-code
  "Build MCP server config for Claude Code CLI (.mcp.json)."
  []
  {"command" "mf"
   "args"    ["lsp-mcp-bridge"]
   "env"     {"MINIFORGE_PROJECT_DIR" "."}})

(defn ^{:stratum 0} claude-desktop-config-path
  "Path to Claude Desktop config file."
  []
  (let [platform (installer/platform-key)]
    (if (str/starts-with? platform "macos")
      (str (fs/home) "/Library/Application Support/Claude/claude_desktop_config.json")
      (str (fs/home) "/.config/Claude/claude_desktop_config.json"))))

(defn ^{:stratum 0} codex-config-path
  "Path to Codex config file."
  []
  (str (fs/home) "/.codex/config.toml"))

(defn ^{:stratum 0} render-codex-mcp-block
  "Render TOML block for Codex MCP server."
  [entry]
  (str "[mcp_servers.miniforge-lsp]\n"
       "command = " (toml/toml-string (get entry "command")) "\n"
       "args = " (toml/toml-array (get entry "args")) "\n"
       "cwd = " (toml/toml-string (get entry "cwd")) "\n"
       "env = " (toml/toml-inline-table (get entry "env")) "\n"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} mcp-server-entry-claude-desktop
  "Build MCP server config for Claude Desktop."
  []
  (let [dir (project-dir)]
    {"command" "mf"
     "args"    ["lsp-mcp-bridge"]
     "cwd"     dir
     "env"     {"MINIFORGE_PROJECT_DIR" dir}}))

(defn ^{:stratum 1} setup-claude-code
  "Write or update .mcp.json in the project root for Claude Code CLI."
  []
  (let [path (str (project-dir) "/.mcp.json")
        existing (config-file/read-json-file path)
        servers (get existing "mcpServers" {})
        updated (assoc existing
                       "mcpServers" (assoc servers
                                           "miniforge-lsp" (mcp-server-entry-claude-code)))]
    (config-file/write-json-file path updated)
    (println "  Claude Code configured. Restart Claude Code to pick up changes.")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} setup-claude-desktop
  "Merge miniforge-lsp entry into Claude Desktop config."
  []
  (let [path (claude-desktop-config-path)]
    (if-not (fs/exists? path)
      (println (str "  Claude Desktop config not found at: " path
                    "\n  Is Claude Desktop installed?"))
      (let [existing (config-file/read-json-file path)
            servers (get existing "mcpServers" {})
            updated (assoc existing
                           "mcpServers" (assoc servers
                                               "miniforge-lsp" (mcp-server-entry-claude-desktop)))]
        (config-file/write-json-file path updated)
        (println "  Claude Desktop configured. Restart Claude Desktop to pick up changes.")))))

(defn ^{:stratum 2} setup-codex
  "Merge miniforge-lsp entry into Codex config (config.toml)."
  []
  (let [path (codex-config-path)
        entry (mcp-server-entry-claude-desktop)
        block (render-codex-mcp-block entry)
        existing (or (config-io/read-config-text path) "")
        cleaned (toml/remove-toml-block existing "mcp_servers.miniforge-lsp")
        updated (toml/append-toml-block cleaned block)]
    (config-io/write-file-atomically! path updated)
    (println (str "  Wrote: " path))
    (println "  Codex configured. Restart Codex to pick up changes.")))

(defn ^{:stratum 2} print-config-preview
  "Print what the MCP configs would look like, without writing anything."
  []
  (println "\nClaude Code CLI (.mcp.json):")
  (println (json/generate-string
            {"mcpServers" {"miniforge-lsp" (mcp-server-entry-claude-code)}}
            {:pretty true}))
  (println "\nClaude Desktop (claude_desktop_config.json):")
  (println (json/generate-string
            {"mcpServers" {"miniforge-lsp" (mcp-server-entry-claude-desktop)}}
            {:pretty true}))
  (println "\nCodex (config.toml):")
  (println (render-codex-mcp-block (mcp-server-entry-claude-desktop)))
  (println "\nRun with --claude-code, --claude-desktop, or --codex to write config files."))
