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
(ns ai.miniforge.workflow.dag-merge-program-keys
  "Which keys of the repository's own config stop a merge step: every key
   of the command-config registry (`dag/command-config-key-patterns`)
   except those config/workflow/dag/merge-program-keys.edn exempts, and
   those of the registry entries it lists as unexempt whatever else they
   match, checked when this namespace loads. A key the registry gains is
   refused until that file exempts it."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding the merge's exempt registry keys."
  "config/workflow/dag/merge-program-keys.edn")

(defn ^{:stratum 0} whole-key-pattern
  "One regex matching a whole config key, newlines in a subsection
   included, when any of PATTERNS does."
  [patterns]
  (re-pattern (str "(?s)(?:" (str/join "|" patterns) ")")))

(defn ^{:stratum 0} key-patterns
  "KEYS-CONFIG, a parsed merge-program-keys.edn, checked: non-empty
   vectors of regexes, each non-empty and without whitespace, the exempt
   ones and the unexempt ones, each of those one of REGISTRY's entries,
   and no other key. Throws for a file that does not fit."
  [keys-config registry]
  (m/coerce [:map {:closed true}
             [:merge/exempt-program-keys [:vector {:min 1} [:re #"\A\S+\z"]]]
             [:merge/unexempt-program-keys [:vector {:min 1} (into [:enum] registry)]]]
            keys-config))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} registry-pattern
  "The registry's keys as one whole-key regex."
  (whole-key-pattern dag/command-config-key-patterns))

(def ^{:stratum 1} patterns
  "`config-path`, checked (`key-patterns`), as whole-key regexes: its
   exempt keys under :exempt, and the registry entries no exemption
   outweighs under :unexempt. A file that does not fit, or an entry Java
   cannot compile, throws when this namespace loads."
  (let [checked (key-patterns (config/load-config-resource config-path) dag/command-config-key-patterns)]
    {:exempt   (whole-key-pattern (:merge/exempt-program-keys checked))
     :unexempt (whole-key-pattern (:merge/unexempt-program-keys checked))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} refused-key?
  "Whether config key K, as `git config --list` gives it, set in the
   repository's own config stops a checked merge step: the registry
   matches it, and an unexempt entry does or no exempt regex does."
  [k]
  (let [{:keys [exempt unexempt]} patterns]
    (boolean (and (re-matches registry-pattern k)
                  (or (re-matches unexempt k) (not (re-matches exempt k)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refused-key? "filter.lfs.smudge")
  (refused-key? "core.hookspath")
  :leave-this-here)
