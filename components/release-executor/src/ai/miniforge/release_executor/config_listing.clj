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
(ns ai.miniforge.release-executor.config-listing
  "The keys the repository's own config sets, from one bounded
   `git config --list`, and which of them set up a hook. A push's check
   (`git/config-hooks-failure`) and a merge step's read the same listing."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} repository-keys
  "The keys in `git config --list --show-scope --name-only -z` output
   `out` that the repository's own config sets: the local and worktree
   scopes, files they include counted, which a process that writes the
   repository can change, unlike the user's global or system config or
   the command line."
  [out]
  (into []
        (comp (filter (comp #{"local" "worktree"} first))
              (map second))
        (partition 2 (str/split (str out) #"\u0000"))))

(defn ^{:stratum 0} hook-key?
  "Whether config key `k` sets up a hook. A hook is defined (git 2.54 and
   later) by hook.<name>.command, its program, and hook.<name>.event, the
   events it runs on; hook.<name>.enabled can turn one back on, and the
   nameless hook.command and hook.event count too. core.hooksPath does
   not turn these off."
  [k]
  (boolean (re-matches #"(?s)hook\.(?:.*\.)?(?:command|event|enabled)" k)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repository-config-keys
  "A shell-success whose :config/keys are the keys the repository's own
   config sets (`repository-keys`), from `git <git-args> config --list` in
   WORKTREE-PATH. That git runs at most the config-list timeout
   (config/release-executor/timeouts.edn), or LIMIT-MS when that is less,
   and at least 1 ms. A shell-failure when that git fails, cannot start,
   runs past its time (`shell/run-bounded` then kills it) or is
   interrupted. An interrupt kills the listing's git, which leaves the
   thread's interrupt flag set. No failure carries :timed-out? or
   :interrupted?: on a push result those keys say the push may have
   reached origin, and this refusal comes before any push. The listing
   reads the config the push does: an :extra-env bound in
   `babashka.process/*defaults*` adds nothing to either
   (:ignore-defaults-env?)."
  ([worktree-path git-args] (repository-config-keys worktree-path git-args nil))
  ([worktree-path git-args limit-ms]
   (let [argv       (into ["git"] (concat git-args ["config" "--list" "--show-scope" "--name-only" "-z"]))
         timeout-ms (cond-> (get timeouts-config/timeouts :release-executor/config-list-timeout-ms)
                      limit-ms (min (max 1 limit-ms)))]
     (try
       (let [listed (shell/run-bounded argv {:dir worktree-path :timeout-ms timeout-ms
                                             :ignore-defaults-env? true})]
         (cond
           (:timed-out? listed)
           (result/shell-failure (msg/t :push/config-timed-out {:timeout-ms timeout-ms}))

           (:interrupted? listed)
           (result/shell-failure (msg/t :push/config-interrupted))

           (not= 0 (:exit listed))
           (result/shell-failure (msg/t :push/config-unreadable {:error (str/trim (str (:err listed)))}))

           :else
           (result/shell-success {:config/keys (repository-keys (:out listed))})))
       (catch Exception e
         (result/shell-failure (msg/t :push/config-unreadable {:error (or (.getMessage e) (str e))})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (repository-config-keys "." [])
  :leave-this-here)
