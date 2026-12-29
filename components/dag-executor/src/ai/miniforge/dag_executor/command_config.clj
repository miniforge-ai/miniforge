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
(ns ai.miniforge.dag-executor.command-config
  "The git config keys that make git or git-lfs run a program, or load
   config that can, as regexes over the whole key: read once from
   config/dag-executor/command-config-keys.edn and checked against
   `KeyPatterns`. The host git guard watches these keys
   (`host-git-guard/command-config-pattern`)."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} KeyPatterns
  "The shape of command-config-keys.edn: a non-empty vector of regexes,
   each non-empty and without whitespace, and no other key."
  [:map {:closed true}
   [:command-config/keys [:vector {:min 1} [:re #"\A\S+\z"]]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked-keys
  "The key regexes in EDN `text`, checked against `KeyPatterns` and each
   compiled as a Java regex: a file that does not fit, or an entry Java
   cannot compile, throws."
  [text]
  (let [ks (get (m/coerce KeyPatterns (edn/read-string text)) :command-config/keys)]
    (run! re-pattern ks)
    ks))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} key-patterns
  "The key regexes of config/dag-executor/command-config-keys.edn
   (`checked-keys`)."
  (checked-keys (slurp (io/resource "config/dag-executor/command-config-keys.edn"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (count key-patterns)
  :leave-this-here)
