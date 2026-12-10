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
(ns ai.miniforge.pr-lifecycle.monitor-fix-guard
  "Whether the PR monitor may start a change-request fix. The fix loop
   writes and commits in the monitor's worktree and then pushes the PR's
   head branch by name, so the worktree must have that branch checked out,
   with no uncommitted or untracked files (the implementer collects every
   dirty file into its fix), at exactly the PR's polled head commit or the commit this monitor
   pushed on top of it (an earlier fix this cycle). Any other commit could
   be unpublished local history that the push would publish. A matching
   name alone is not enough: a fork's PR from its own `main` would then
   commit onto, and push to, this repository's `main`.
   Git runs without the variables that bind it to another repository, as
   the fix loop's own git commands do."
  (:require
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-output
  "Trimmed stdout of `git args` run in `dir`, or nil when git fails. The
   environment is `release/local-git-env`: an inherited GIT_DIR or
   GIT_WORK_TREE would otherwise point git at another repository."
  [dir & args]
  (let [{:keys [exit out]} (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                                  "git" args)]
    (when (zero? exit)
      (str/trim out))))

(defn ^{:stratum 0} pushed-head
  "The commit this monitor pushed to the PR in `pr-info` on top of the
   head it polled, or nil. `state` is the monitor state."
  [state pr-info]
  (let [{:keys [polled pushed]} (get-in state [:fix-heads (:pr/number pr-info)])]
    (when (= polled (:pr/sha pr-info))
      pushed)))

(defn ^{:stratum 0} record-pushed-head
  "`state` noting that this monitor pushed `sha` to the PR in `pr-info`
   on top of the head it polled."
  [state pr-info sha]
  (assoc-in state [:fix-heads (:pr/number pr-info)] {:polled (:pr/sha pr-info) :pushed sha}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked-out-branch
  "{:branch :sha} checked out in `worktree-path`, or nil when git cannot
   say."
  [worktree-path]
  (let [branch (git-output worktree-path "rev-parse" "--abbrev-ref" "HEAD")
        sha (git-output worktree-path "rev-parse" "HEAD")]
    (when (and branch sha)
      {:branch branch :sha sha})))

(defn ^{:stratum 1} dirty?
  "True when `worktree-path` has uncommitted changes or untracked files,
   or git cannot say."
  [worktree-path]
  (not= "" (git-output worktree-path "status" "--porcelain" "--untracked-files=all")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fix-refusal
  "Nil when a change-request fix may start for `pr-info`; otherwise the
   handler result (a schema/failure carrying :reason) explaining why not,
   after logging it. `config` is the monitor config (:worktree-path
   :generate-fn :logger); `pushed` is the commit this monitor pushed on
   top of the PR's polled head (`pushed-head`), or nil."
  [{:keys [worktree-path generate-fn logger]} pr-info pushed]
  (let [{branch :pr/branch sha :pr/sha} pr-info
        head (when generate-fn (checked-out-branch worktree-path))]
    (cond
      (not generate-fn)
      (let [message (messages/system-t :monitor/fix-without-generate-fn)]
        (when logger
          (log/warn logger :pr-monitor :handler/no-generate-fn {:message message}))
        (schema/failure :fix message {:reason :no-generate-fn}))

      (or (str/blank? branch)
          (not= branch (:branch head))
          (not (contains? (disj #{sha pushed} nil) (:sha head))))
      (let [message (messages/system-t :monitor/worktree-not-on-pr-branch
                                       {:branch branch :checked-out (:branch head)
                                        :sha sha :head (:sha head) :path worktree-path})]
        (when logger
          (log/warn logger :pr-monitor :handler/worktree-not-on-pr-branch
                    {:message message :data {:pr-number (:pr/number pr-info)}}))
        (schema/failure :fix message {:reason :worktree-not-on-pr-branch
                                      :pr/branch branch :pr/sha sha :checked-out head}))

      (dirty? worktree-path)
      (let [message (messages/system-t :monitor/worktree-dirty {:path worktree-path})]
        (when logger
          (log/warn logger :pr-monitor :handler/worktree-dirty
                    {:message message :data {:pr-number (:pr/number pr-info)}}))
        (schema/failure :fix message {:reason :worktree-dirty})))))
