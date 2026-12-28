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
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.branch-rebase.origin-config :as origin-config]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} replay-args
  "Global git options for the replay's repository. Its sparse checkout
   names no file, so none is written but one that a conflict is in. It
   does no upkeep: the objects it reads are not its own."
  ;; With a promisor named, git accepts that a file it does not write is missing. Lazy fetching is off, so it asks none.
  ["-c" "core.sparseCheckout=true" "-c" "core.sparseCheckoutCone=false" "-c" "remote.none.promisor=true" "-c" "maintenance.auto=false" "-c" "gc.auto=0"])

(defn ^{:stratum 0} git
  "`fix-stage/git-result` of `args` in `dir`, which reads only the objects
   the repository has: dag/ok of git's trimmed output, or dag/err."
  [dir & args]
  (apply fix-stage/git-result dir (checkout-config/own-objects-env) nil args))

(defn- ^{:stratum 0} piped
  "`git` of `args`, given `in`, text or a file, on stdin."
  [dir in & args]
  (let [{:keys [exit out err]} (bounded-git/run dir (fix-stage/git-env (checkout-config/own-objects-env) nil)
                                                (concat fix-stage/fix-git-args args) {:in in})]
    (if (zero? exit)
      (dag/ok (str/trim out))
      (dag/err :git-failed (redaction/redact (str/trim (str err)))))))

(defn ^{:stratum 0} commit-of
  "Names commit `sha` and nothing else: git takes a bare id for a branch
   when one has that name."
  [sha]
  (str sha "^{commit}"))

(defn ^{:stratum 0} branch-ref
  "The full name of `branch`, which git reads as no option and no path."
  [branch]
  (str "refs/heads/" branch))

(defn ^{:stratum 0} checkout-git
  "`fix-stage/git-result` of `args` in the checkout `worktree-path`, once
   `origin-config/checked` lets git run there. In a partial clone git can
   fetch the objects of the files it writes."
  [worktree-path & args]
  (dag/when-let-ok [_checked (origin-config/checked worktree-path)]
    (apply fix-stage/git-result worktree-path (release/local-git-env) nil args)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} keep!
  "Give the repository of `worktree-path`, as one pack, the objects that
   the replay in `dir` wrote on commit `base`. That runs no program."
  [worktree-path dir base]
  ;; Not by a fetch, which would take `dir` through the url rewrites of the checkout's config.
  ;; pack.packSizeLimit could split the pack into several files. A file per object would take minutes for a large replay.
  (let [packs (str (fs/path dir ".git" "replay"))]
    (dag/when-let-ok [{id :data} (piped dir (str "HEAD\n^" base "\n") "-c" "pack.packSizeLimit=0"
                                        "pack-objects" "-q" "--revs" "--local" packs)]
      (piped worktree-path (fs/file (str packs "-" id ".pack")) "index-pack" "--stdin"))))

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
                        {settings :data} (origin-config/checked worktree-path)
                        _replayed (apply git dir (concat replay-args (checkout-config/signature-args worktree-path settings)
                                                         ["rebase" "--merge" (commit-of base)]))
                        {sha :data} (git dir "rev-parse" "--verify" (commit-of "HEAD"))
                        _kept (keep! worktree-path dir base)]
        (dag/ok sha))
      (finally (try+ (fs/delete-tree dir) (catch Exception _ nil))))))

;------------------------------------------------------------------------------ Rich Comment
(comment (commits! "/path/to/worktree" "<base sha>" "<tip sha>"))
