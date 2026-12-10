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
(ns ai.miniforge.lsp-mcp-bridge.config-file
  "Reading and writing the JSON config files MCP clients keep."
  (:require
   [babashka.fs :as fs]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} read-json-file
  "Read and parse a JSON file. Returns {} if missing or invalid."
  [path]
  (if (fs/exists? path)
    (try (json/parse-string (slurp path))
         (catch Exception _ {}))
    {}))

(defn ^{:stratum 0} write-json-file
  "Write data as formatted JSON to a file."
  [path data]
  (fs/create-dirs (fs/parent path))
  (spit path (json/generate-string data {:pretty true}))
  (println (str "  Wrote: " path)))
