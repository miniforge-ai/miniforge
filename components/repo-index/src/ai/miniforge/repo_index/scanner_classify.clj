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
(ns ai.miniforge.repo-index.scanner-classify
  "Config-driven language detection and generated-file patterns for the
   scanner (`repo-index.scanner`)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Configuration (loaded from EDN resource)
(def ^{:stratum 0} ^:private config-path "config/repo-index/scanner.edn")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private scanner-config
  "The :repo-index/scanner map of the resource at `config-path`, read once;
   {} when the resource is missing."
  (delay
    (if-let [res (io/resource config-path)]
      (get (edn/read-string (slurp res)) :repo-index/scanner {})
      {})))

;------------------------------------------------------------------------------ Layer 2

;; Language detection
(defn ^{:stratum 2} detect-language
  "Detect language from file path extension or special filename."
  [path]
  (let [filename (last (str/split path #"/"))
        lower-filename (str/lower-case filename)]
    (or (get (get @scanner-config :special-filenames {}) lower-filename)
        (when-let [ext (last (re-find #"\.(\w+)$" filename))]
          (get (get @scanner-config :extension->language {}) (str/lower-case ext))))))

;; Generated file detection
(defn ^{:stratum 2} generated-by-path?
  "Check if a file path matches known generated file patterns."
  [path]
  (boolean (some #(re-find (re-pattern %) path)
                 (get @scanner-config :generated-path-patterns []))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (detect-language "src/foo.clj")
  (generated-by-path? "package-lock.json")
  :leave-this-here)
