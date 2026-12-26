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
(ns ai.miniforge.pr-lifecycle.branch-rebase.replay
  "Replay a branch's commits on another commit, in a repository made for
   it that reads the checkout's objects, and of its config only what says
   who commits and how a commit is signed. No merge driver or filter that
   the checkout names runs there, and no process at work in the checkout
   moves its HEAD. A replay that stops, or is interrupted, leaves nothing
   in the checkout to take back."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} signature-settings
  "Matches the settings, as `git config --null` lists them, that say who
   commits, and whether and with which program and key a commit is signed:
   all that a replay takes from the checkout's config."
  #"(?s)(user\.(name|email|signingkey)|committer\.(name|email)|commit\.gpgsign|gpg\..+?)(\n.*)?")

(def ^{:private true :stratum 0} replay-args
  "Global git options for the replay's repository. Its sparse checkout
   names no file, so none is written but one that a conflict is in. It
   does no upkeep: the objects it reads are not its own."
  ["-c" "core.sparseCheckout=true" "-c" "core.sparseCheckoutCone=false" "-c" "maintenance.auto=false" "-c" "gc.auto=0"])

(defn ^{:stratum 0} git
  "`fix-stage/git-result` of `args` in `dir`: dag/ok of git's trimmed
   output, or dag/err with its error."
  [dir & args]
  (apply fix-stage/git-result dir (release/local-git-env) nil args))

(defn ^{:stratum 0} commit-of
  "Names commit `sha` and nothing else: git takes a bare id for a branch
   when one has that name."
  [sha]
  (str sha "^{commit}"))

(defn ^{:stratum 0} branch-ref
  "The full name of `branch`, which git reads as no option and no path."
  [branch]
  (str "refs/heads/" branch))

(defn- ^{:stratum 0} option
  "`setting`, a name and a value as `git config --null` lists them, as git's
   -c takes it: one with no value has no `=`, and is true. Git looks for a
   key, and for a program whose name has a `/`, from the top of the
   checkout. One that is a file there gets its full path."
  [worktree-path setting]
  (let [[k v]    (str/split setting #"\n" 2)
        program? (re-matches #"gpg\.(.+\.)?program" k)
        path?    (and v (if program? (str/includes? v "/") (= "user.signingkey" k)))
        file     (when path? (fs/absolutize (fs/path worktree-path v)))
        value    (if (and file (fs/regular-file? file)) (str file) v)]
    (cond-> k value (str "=" value))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checkout-git
  "`git` of `args` in the checkout `worktree-path`, refused while its
   config defines a hook: a process at work there can add one meanwhile."
  [worktree-path & args]
  (dag/when-let-ok [_no-hooks (fix-stage/check-hooks worktree-path)]
    (apply git worktree-path args)))

(defn- ^{:stratum 1} signature-args
  "dag/ok of the global git options that give the replay the
   `signature-settings` of `worktree-path`, or dag/err when git cannot
   list them."
  [worktree-path]
  (dag/when-let-ok [{settings :data} (git worktree-path "config" "--null" "--list")]
    (dag/ok (mapcat (fn [setting] ["-c" (option worktree-path setting)])
                    (filter (partial re-matches signature-settings) (str/split settings #"\u0000"))))))

(defn- ^{:stratum 1} repository!
  "Make `dir`, an empty directory, a repository that reads the objects of
   `worktree-path`, and has the history a shallow one ends at. HEAD is
   detached at commit `tip`, with no file written. dag/ok, or dag/err."
  [dir worktree-path tip]
  (dag/when-let-ok [{found :data} (git worktree-path "rev-parse" "--show-object-format" "--path-format=absolute"
                                       "--git-path" "objects" "--git-path" "shallow")]
    (let [[object-format objects shallow] (str/split-lines found)
          git-dir (fs/path dir ".git")]
      (dag/when-let-ok [_made (git dir "init" "--quiet" "--template=" (str "--object-format=" object-format))]
        (run! fs/create-dirs [(fs/path git-dir "objects" "info") (fs/path git-dir "info")])
        (spit (str (fs/path git-dir "objects" "info" "alternates")) (str objects "\n"))
        (spit (str (fs/path git-dir "info" "sparse-checkout")) "")
        (when (fs/exists? shallow)
          (fs/copy shallow (fs/path git-dir "shallow")))
        (apply git dir (concat replay-args ["checkout" "--quiet" "--detach" (commit-of tip)]))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} commits!
  "Replay the commits that `tip` has and `base` lacks on `base`: dag/ok of
   the commit they end in, which the repository of `worktree-path` then
   holds too, with no ref to it; or dag/err. The replay's own repository
   is deleted afterwards."
  [worktree-path base tip]
  (let [dir (str (fs/create-temp-dir {:prefix "miniforge-rebase-"}))]
    (try+
     (dag/when-let-ok [_ready (repository! dir worktree-path tip)
                       {signature :data} (signature-args worktree-path)
                       _replayed (apply git dir (concat replay-args signature ["rebase" "--merge" (commit-of base)]))
                       {sha :data} (git dir "rev-parse" "--verify" (commit-of "HEAD"))
                       _kept (checkout-git worktree-path "fetch" "--quiet" "--no-tags" "--no-recurse-submodules" dir "HEAD")]
       (dag/ok sha))
     (finally (try+ (fs/delete-tree dir) (catch Exception _ nil))))))

;------------------------------------------------------------------------------ Rich Comment
(comment (commits! "/path/to/worktree" "<base sha>" "<tip sha>"))
