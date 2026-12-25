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
(ns ai.miniforge.pr-lifecycle.fix-spec-config
  "The largest PR diff a comment-fix spec carries, read from
   config/pr-lifecycle/fix-spec.edn and checked against `FixSpecConfig`
   when this namespace loads."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-max-diff-bytes
  "Cap used when config/pr-lifecycle/fix-spec.edn leaves
   :pr-lifecycle/fix-spec-max-diff-bytes out: 64 KiB, the value that file
   ships with."
  (* 64 1024))

(def ^{:stratum 0} config-path
  "Classpath resource holding the comment-fix spec's diff cap."
  "config/pr-lifecycle/fix-spec.edn")

(def ^{:stratum 0} FixSpecConfig
  "The cap is a positive whole number of bytes."
  [:map [:pr-lifecycle/fix-spec-max-diff-bytes [:int {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-max-diff-bytes
  "The cap `config`, a parsed fix-spec.edn, sets, or
   `default-max-diff-bytes` when it leaves the key out. Throws when the value
   fails `FixSpecConfig`, so a bad cap stops startup instead of reaching a
   fix spec."
  [config]
  (let [checked (m/coerce FixSpecConfig
                          (merge {:pr-lifecycle/fix-spec-max-diff-bytes default-max-diff-bytes}
                                 config))]
    (get checked :pr-lifecycle/fix-spec-max-diff-bytes)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} max-diff-bytes
  "Largest PR diff, in bytes, that one comment-fix spec carries, from
   `config-path`. A missing or malformed file throws, as
   `config/load-config-resource` does."
  (configured-max-diff-bytes (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  max-diff-bytes
  (configured-max-diff-bytes {})
  (configured-max-diff-bytes {:pr-lifecycle/fix-spec-max-diff-bytes 1024})
  :leave-this-here)
