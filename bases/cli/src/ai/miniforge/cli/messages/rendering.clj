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
(ns ai.miniforge.cli.messages.rendering
  "Template-value rendering for CLI catalog messages. Split out of
   `ai.miniforge.cli.messages` (rule 210: the combined namespace measured 4
   real layers, max 3). `render-value` recursively walks strings, vectors,
   and maps loaded from EDN resources, interpolating `{param}` placeholders
   via `render-string`."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} render-string
  "Replace each {name} token in `template` with its param's value, in one
   pass: text a value brings in is not scanned again, and a token with no
   param stays as written."
  [template params]
  (let [by-name (into {} (map (fn [[k v]] [(name k) v])) params)]
    (str/replace template #"\{([^{}]+)\}"
                 (fn [[token param-name]]
                   (if (contains? by-name param-name)
                     (str (get by-name param-name))
                     token)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} render-value
  [value params]
  (cond
    (string? value) (render-string value params)
    (vector? value) (mapv #(render-value % params) value)
    (map? value) (into {} (map (fn [[key entry]]
                                 [key (render-value entry params)]))
                       value)
    :else value))
