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
(ns ai.miniforge.agent.scope-paths
  "Shared exact-file and directory containment for agent scope checks."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} normalized [entry] (str/replace entry #"/+$" ""))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} matches? [path entry]
  (let [root (normalized entry)]
    (or (= path root) (str/starts-with? path (str root "/")))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} in-scope? [scope path]
  (boolean (some (partial matches? path) scope)))
