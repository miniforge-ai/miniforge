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
(ns ai.miniforge.lsp-mcp-bridge.toml
  "TOML rendering for the Codex MCP config, and replacing one block of
   a TOML file's text."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} toml-escape
  "Escape a string for TOML output."
  [value]
  (-> value
      (str/replace "\\" "\\\\")
      (str/replace "\"" "\\\"")))

(defn ^{:stratum 0} remove-toml-block
  "Remove a TOML block by header (e.g., mcp_servers.miniforge-lsp)."
  [content header]
  (let [lines (str/split-lines (or content ""))
        header-line (str "[" header "]")]
    (loop [remaining lines
           acc []
           skipping? false]
      (if (empty? remaining)
        (str/join "\n" acc)
        (let [line (first remaining)
              trimmed (str/trim line)
              is-header (re-matches #"^\s*\[.+\]\s*$" line)]
          (cond
            (and (not skipping?) (= trimmed header-line))
            (recur (rest remaining) acc true)

            (and skipping? is-header)
            (recur remaining acc false)

            skipping?
            (recur (rest remaining) acc true)

            :else
            (recur (rest remaining) (conj acc line) false)))))))

(defn ^{:stratum 0} append-toml-block
  "Append a TOML block to existing content, ensuring separation."
  [content block]
  (let [content (str/trim (or content ""))]
    (str (when (seq content) (str content "\n\n"))
         block
         "\n")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} toml-string
  "Render a TOML string value."
  [value]
  (str "\"" (toml-escape value) "\""))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} toml-array
  "Render a TOML array of strings."
  [values]
  (str "[" (str/join ", " (map toml-string values)) "]"))

(defn ^{:stratum 2} toml-inline-table
  "Render a TOML inline table from a string map."
  [m]
  (str "{ "
       (str/join ", "
                 (map (fn [[k v]]
                        (str (name k) " = " (toml-string v)))
                      m))
       " }"))
