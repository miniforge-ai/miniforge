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
(ns ai.miniforge.phase.file-context-config
  "The limits on the existing files `file-context/load-files-in-scope`
   reads, from config/phase/file-context.edn, checked against
   `FileContextConfig` when this namespace loads."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-limits
  "Limits used for a key config/phase/file-context.edn leaves out: the
   values that file ships with."
  {:max-files 25
   :max-lines-per-file 500})

(def ^{:stratum 0} config-path
  "Classpath resource holding the file-loading limits."
  "config/phase/file-context.edn")

(def ^{:stratum 0} FileContextConfig
  "Both limits are positive whole numbers."
  [:map
   [:file-context/max-files [:int {:min 1}]]
   [:file-context/max-lines-per-file [:int {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-limits
  "The limits `config`, a parsed file-context.edn, sets, as
   {:max-files :max-lines-per-file}, with `default-limits` for a key it
   leaves out. Throws when a value fails `FileContextConfig`, so a bad limit
   stops startup instead of reaching an agent's prompt."
  [config]
  (let [checked (m/coerce FileContextConfig
                          (merge {:file-context/max-files (:max-files default-limits)
                                  :file-context/max-lines-per-file
                                  (:max-lines-per-file default-limits)}
                                 config))]
    {:max-files (get checked :file-context/max-files)
     :max-lines-per-file (get checked :file-context/max-lines-per-file)}))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} limits
  "Limits for file loading, from `config-path`; a caller overrides them
   through `load-files-in-scope`'s opts map. A missing or malformed file
   throws, as `config/load-config-resource` does."
  (configured-limits (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  limits
  (configured-limits {})
  (configured-limits {:file-context/max-files 10})
  :leave-this-here)
