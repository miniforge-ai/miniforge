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
(ns ai.miniforge.repo-index.search-lex-config
  "Search configuration for `repo-index.search-lex`, loaded once from an
   EDN resource."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

;; Configuration (loaded from EDN resource)
(def ^{:stratum 0} ^:private config-path "config/repo-index/search.edn")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} load-search-config []
  (if-let [res (io/resource config-path)]
    (get (edn/read-string (slurp res)) :repo-index/search {})
    {}))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} search-config (delay (load-search-config)))
