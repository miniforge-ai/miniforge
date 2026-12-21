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
   [ai.miniforge.lsp-mcp-bridge.config-io :as config-io]
   [ai.miniforge.lsp-mcp-bridge.messages :as messages]
   [cheshire.core :as json]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parse-single-json-object
  "The one JSON object in text, {} for blank text (nothing to lose), else
   throws. Consumes every root value, because cheshire's parse-string would
   silently ignore content after the first."
  [text]
  (if (str/blank? text)
    {}
    (let [values (vec (json/parsed-seq (java.io.StringReader. text)))]
      (if (and (= 1 (count values)) (map? (first values)))
        (first values)
        (throw (ex-info (messages/t :config/not-one-object) {:values (count values)}))))))

(defn ^{:stratum 0} write-json-file
  "Write data as formatted JSON to a file."
  [path data]
  (config-io/write-file-atomically! path (json/generate-string data {:pretty true}))
  (println (str "  Wrote: " path)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-json-file
  "Read and parse a JSON config file. Returns {} for a missing or blank file.
   A file that is unreadable, or is not exactly one JSON object, throws, so a
   caller that merges into it never rewrites a config it could not fully read."
  [path]
  (if-let [text (config-io/read-config-text path)]
    (try (parse-single-json-object text)
         (catch Exception e
           (throw (ex-info (messages/t :config/unparseable {:path (str path)})
                           {:path (str path)} e))))
    {}))
