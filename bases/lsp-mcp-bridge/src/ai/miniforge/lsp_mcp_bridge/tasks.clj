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
(ns ai.miniforge.lsp-mcp-bridge.tasks
  "bb task implementations for LSP server management.

   Provides CLI commands for installing LSP servers and configuring
   Claude Code / Claude Desktop / Codex to use the miniforge LSP-MCP bridge.
   Each client's config is built and written in `client-config`.

   Layer 0: Name resolution, display helpers and the lsp:setup clients
   Layer 1: lsp:status and lsp:setup
   Layer 2: lsp:install"
  (:require
   [ai.miniforge.lsp-mcp-bridge.client-config :as client-config]
   [ai.miniforge.lsp-mcp-bridge.config :as config]
   [ai.miniforge.lsp-mcp-bridge.installer :as installer]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} build-name-index
  "Build lookup from user-friendly names to registry server entries.

   Accepts short language names (clojure, typescript, go) and exact
   registry keys (clojure-lsp, gopls, pyright). Case-insensitive."
  [registry]
  (reduce-kv
   (fn [idx server-key entry]
     (let [tool-id-name (name (:tool-id entry))
           server-key-str (name server-key)]
       (-> idx
           (assoc (str/lower-case tool-id-name) {:server-key server-key :entry entry})
           (assoc (str/lower-case server-key-str) {:server-key server-key :entry entry}))))
   {}
   (:servers registry)))

(defn ^{:stratum 0} all-server-entries
  "Get all server entries from the registry."
  [registry]
  (map (fn [[k v]] {:server-key k :entry v})
       (:servers registry)))

(defn ^{:stratum 0} method-label
  "Human-readable label for an install method."
  [entry]
  (case (get entry :install-method :github)
    :github     "github release"
    :npm        "npm"
    :go-install "go install"
    :custom     "manual install"
    (name (get entry :install-method :github))))

(defn ^{:stratum 0} pad
  "Right-pad a string to the given width."
  [s width]
  (str s (apply str (repeat (max 1 (- width (count s))) " "))))

(def ^{:stratum 0} ^:private client-registry
  {"--claude-code"    {:label "Claude Code"    :fn client-config/setup-claude-code}
   "--claude-desktop" {:label "Claude Desktop" :fn client-config/setup-claude-desktop}
   "--codex"          {:label "Codex"          :fn client-config/setup-codex}
   "--codex-cli"      {:label "Codex CLI"      :fn client-config/setup-codex}
   "--codex-desktop"  {:label "Codex Desktop"  :fn client-config/setup-codex}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-server-names
  "Resolve CLI arg names to server entries.
   Returns seq of {:server-key :entry} or prints error for unknown names."
  [registry names]
  (let [idx (build-name-index registry)]
    (keep (fn [n]
            (let [n (str/lower-case n)]
              (if-let [found (get idx n)]
                found
                (do (println (str "  Unknown LSP server: " n))
                    (println (str "  Available: "
                                  (str/join ", " (sort (map #(name (-> % val :tool-id))
                                                            (:servers registry))))))
                    nil))))
          names)))

(defn ^{:stratum 1} status
  "Show installation status of all LSP servers."
  []
  (let [cfg (config/load-config)
        registry (:registry cfg)
        platform (installer/platform-key)]
    (println (str "LSP Server Status (platform: " platform ")"))
    (println (apply str (repeat 55 "\u2500")))
    (doseq [[server-key entry] (sort-by key (:servers registry))]
      (let [binary (:binary entry)
            resolved (installer/resolve-binary binary)]
        (if resolved
          (println (str "  \u2713 " (pad (name server-key) 30) resolved))
          (println (str "  \u2717 " (pad (name server-key) 30)
                        "not installed (" (method-label entry) ")")))))))

(defn ^{:stratum 1} setup
  "Generate MCP config for one or more clients.

   Arguments:
   - args - Client flags (--claude-code, --claude-desktop, --codex, --codex-cli,
     --codex-desktop) or empty for a preview of all configs"
  [args]
  (if (empty? args)
    (client-config/print-config-preview)
    (doseq [arg args]
      (if-let [{:keys [fn]} (get client-registry arg)]
        (fn)
        (println (str "  Unknown client: " arg
                      "\n  Available: " (str/join ", " (sort (keys client-registry)))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} install
  "Install LSP servers. With no args, installs all enabled servers.
   With args, installs only the named servers.

   Arguments:
   - args - Command-line args (server names or empty for all)"
  [args]
  (let [cfg (config/load-config)
        registry (:registry cfg)
        targets (if (seq args)
                  (resolve-server-names registry args)
                  (all-server-entries registry))]
    (when (empty? targets)
      (println "No LSP servers to install.")
      (System/exit 1))
    (println (str "Installing " (count targets) " LSP server(s)...\n"))
    (let [results
          (doall
           (for [{:keys [entry]} targets]
             (let [binary (:binary entry)
                   tool-id (:tool-id entry)
                   resolved (installer/resolve-binary binary)]
               (if resolved
                 (do (println (str "  \u2713 " (name tool-id) " already installed (" resolved ")"))
                     :already-installed)
                 (do (print (str "  \u2026 Installing " (name tool-id) "..."))
                     (flush)
                     (let [result (installer/ensure-installed registry tool-id [binary])]
                       (if (response/anomaly-map? result)
                         (do (println (str "\r  \u2717 " (name tool-id) " failed: "
                                           (:anomaly/message result)))
                             :failed)
                         (do (println (str "\r  \u2713 " (name tool-id) " installed ("
                                           (first (:command result)) ")"))
                             :installed))))))))]
      (println)
      (let [freqs (frequencies results)]
        (println (str "Done: "
                      (get freqs :installed 0) " installed, "
                      (get freqs :already-installed 0) " already present, "
                      (get freqs :failed 0) " failed"))
        (when (pos? (get freqs :failed 0))
          (System/exit 1))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (status)
  (install [])
  (install ["clojure"])
  (setup [])
  (setup ["--claude-code"])

  :leave-this-here)
