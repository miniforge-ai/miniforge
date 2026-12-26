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
(ns ai.miniforge.pr-lifecycle.fix-helper-rules
  "The rules of config/pr-lifecycle/fix-helpers.edn that `fix-helpers`
   applies, read once and checked against `HelperRules`."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} HelperRules
  "The shape of config/pr-lifecycle/fix-helpers.edn: every key, and no
   other, each name, path or option string non-empty and without
   whitespace, each list of them a vector, each ssh setting key :value or
   :path, and a positive link limit."
  (let [word [:re #"\A\S+\z"]
        names [:vector word]]
    [:map {:closed true}
     [:fix-helpers/interpreters names]
     [:fix-helpers/project-runners names]
     [:fix-helpers/code-options [:map {:closed true} [:short word] [:long names]]]
     [:fix-helpers/stdin-roots names]
     [:fix-helpers/git-programs names]
     [:fix-helpers/git-options names]
     [:fix-helpers/ssh-programs names]
     [:fix-helpers/ssh-refused-options word]
     [:fix-helpers/ssh-argument-options word]
     [:fix-helpers/ssh-config-keys [:map-of word [:enum :value :path]]]
     [:fix-helpers/max-links [:int {:min 1}]]]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked-rules
  "The rules in EDN `text`, checked against `HelperRules`: rules that do
   not fit it throw, so a malformed file stops the first check that reads
   it."
  [text]
  (m/coerce HelperRules (edn/read-string text)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} helper-rules
  "The rules of config/pr-lifecycle/fix-helpers.edn, read once and
   checked (`checked-rules`)."
  (delay (checked-rules (slurp (io/resource "config/pr-lifecycle/fix-helpers.edn")))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (keys @helper-rules)
  :leave-this-here)
