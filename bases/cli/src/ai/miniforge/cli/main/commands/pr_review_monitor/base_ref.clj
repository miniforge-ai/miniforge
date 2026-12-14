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
(ns ai.miniforge.cli.main.commands.pr-review-monitor.base-ref
  "The base-branch lookup for `pr review-monitor`. Split out of
   `commands.pr-review-monitor` (rule 210: that namespace measured 4
   layers, max 3).

   Layer 0: the PR's base ref from `gh pr view`"
  (:require
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gh-pr-base-ref
  "Resolve the base-branch ref for `pr-number` via `gh pr view`,
   running in `worktree-path` so {owner}/{repo} resolves from the
   git remote. Returns `\"origin/<base>\"` or nil on failure."
  [worktree-path pr-number]
  (try
    (let [r (process/shell {:dir (str worktree-path)
                            :out :string
                            :err :string
                            :continue true}
                           "gh" "pr" "view" (str pr-number)
                           "--json" "baseRefName"
                           "--jq" ".baseRefName")]
      (when (zero? (:exit r))
        (let [name (str/trim (:out r ""))]
          (when (seq name) (str "origin/" name)))))
    (catch Throwable _ nil)))
