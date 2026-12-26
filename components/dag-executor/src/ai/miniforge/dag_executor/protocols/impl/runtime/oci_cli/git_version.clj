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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-version
  "The oldest git a task image's capsule, or the git helper, needs for each
   use, and the checks of `git --version` output against it."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} floors
  "The oldest git, as [major minor], for each use in a capsule:
   per-command credentials, which git reads from GIT_CONFIG_COUNT from
   2.31; and the merge of a DAG task's parents, whose ort strategy git
   declared ready for general use in 2.33 (it is selectable from 2.30).
   The host's merge uses ort too. In the git helper (`git-helper`), a
   fetch from a bundle that checks the bundle's objects
   (transfer.fsckObjects): 2.43.7 fetched a bundle holding a tree entry
   named .git, or a commit whose author has no email, and 2.53.0 refused
   both. The floor is the git the helper's image pins, 2.56.1
   (Dockerfile.git-helper)."
  {:credentials [2 31]
   :merge       [2 33]
   :bundle-fsck [2 56]})

(defn ^{:stratum 0} version
  "The [major minor] of the git `version-result`, the exec result of
   `git --version`, names, or nil for output it cannot parse."
  [version-result]
  (when-let [[_ major minor] (re-find #"git version (\d+)\.(\d+)" (str (get-in version-result [:data :stdout])))]
    [(parse-long major) (parse-long minor)]))

(defn ^{:stratum 0} version-text
  "The trimmed `git --version` output in `version-result`."
  [version-result]
  (str/trim (str (get-in version-result [:data :stdout]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} below?
  "True when `version-result`, the exec result of `git --version`, names a
   git older than `floor`. False for that git or a newer one, and for
   output it cannot parse."
  [version-result floor]
  (boolean (some-> (version version-result) (compare floor) neg?)))

(defn ^{:stratum 1} at-least?
  "True when `version-result` names `floor` or a newer git. False for an
   older one, and for output it cannot parse."
  [version-result floor]
  (boolean (some-> (version version-result) (compare floor) neg? not)))
