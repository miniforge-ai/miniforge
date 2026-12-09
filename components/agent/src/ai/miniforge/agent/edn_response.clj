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
(ns ai.miniforge.agent.edn-response
  "Read the EDN map an LLM response carries, bare or in a fenced block."
  (:require [ai.miniforge.patterns.interface :as patterns]
            [clojure.edn :as edn]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-map
  "The first EDN form of TEXT when it is a map, else nil. The EDN reader
   throws on malformed text, and LLM text often is; for a parser, a read
   that fails holds no map."
  [text]
  (try+
    (let [form (edn/read-string text)]
      (when (map? form) form))
    (catch Exception _
      nil)))

(defn- ^{:stratum 0} fenced-text
  "The text after RESPONSE's first clojure, edn or untagged fence line."
  [response]
  (second (re-find patterns/edn-fenced-form response)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} response-map
  "RESPONSE read whole when that is a map, else the first form after its
   first fence when that is a map. A bare map is never searched for fences:
   any fence in it is inside one of its strings."
  [response]
  (when (string? response)
    (or (read-map response)
        (some-> (fenced-text response) read-map))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-response-map
  "The EDN map an LLM RESPONSE carries, bare or in a clojure, edn or
   untagged fenced block, when VALID? accepts it. Nil when RESPONSE is not a
   string, holds no map, or VALID? rejects the map. A bare map decides the
   result on its own, so a fence quoted in one of its strings is never read
   as an opening fence."
  [valid? response]
  (let [m (response-map response)]
    (when (and m (valid? m)) m)))

(comment
  (read-response-map any? "{:summary \"x\n```bash\nls\n```\n\"}")
  (read-response-map any? "Review:\n```clojure\n{:review/decision :approved}\n```"))
