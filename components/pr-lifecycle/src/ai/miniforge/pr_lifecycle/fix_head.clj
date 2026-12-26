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
(ns ai.miniforge.pr-lifecycle.fix-head
  "The commits a fix push may carry. The fix gates read the changes from
   the commit HEAD named before the session, and `fix-loop/commit-fix`
   commits onto HEAD. A session that commits would have the fix commit,
   and so its push, carry commits the gates never read: an agent that
   commits a credential and removes it in a second commit leaves a clean
   tree and the credential in the pushed history. A session that moves
   the branch leaves commits there that the checkout's other pushes
   send. The fix loop reads `state` before and after each session and
   refuses the fix when it changed. A process the session left running
   can still commit or edit files before the fix is committed, so the fix
   commit itself must be one commit on the recorded head
   (`unpushable-commits`), and its files (`commit-files`) pass the gates
   again before it is pushed by its id.
   Every attempt measures from one commit, pinned when the fix loop
   starts: the PR branch's tip on origin (`remote-tip`). An attempt whose
   commit step failed may leave a commit behind, and an attempt that
   read HEAD afresh would take it as its base and push it unread.
   Git runs in the worktree with the environment the fix loop gives it."
  (:require
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.fix-objects :as fix-objects]
   [ai.miniforge.pr-lifecycle.git-object :as git-object]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-out
  "Stdout of `git args` run in `worktree-path` from `git-env`, under
   `bounded-git-config/timeout-ms`, or nil when git fails, cannot start,
   runs past the deadline or is interrupted (`bounded-git/run`). Objects
   are read as the fix's push reads them (`release/pinned-object-args` and
   `release/pinned-object-env`): no replace ref, graft, commit-graph file
   or pack bitmap changes a commit's parents or files. No hooks-directory
   hook or fsmonitor runs (`git-dir/hooks-disabled-args`)."
  [worktree-path git-env & args]
  (let [env                (merge git-env release/pinned-object-env)
        {:keys [exit out]} (try+ (bounded-git/run worktree-path env
                                                  (concat release/pinned-object-args
                                                          git-dir/hooks-disabled-args args))
                                 (catch Exception _ nil))]
    (when (= 0 exit)
      out)))

(defn ^{:stratum 0} remote-tip
  "{:sha s}, the commit `branch` names on origin, the remote the fix is
   pushed to, asked with hooks, fsmonitor and ext:: off as the push is
   (`git-dir/hooks-disabled-args`); or {:error message} when origin
   cannot be asked or has no such branch."
  [worktree-path branch]
  (let [{:keys [success? sha error]} (release/remote-branch-sha! worktree-path branch nil
                                                                 git-dir/hooks-disabled-args)]
    (cond
      (not success?) {:error (str error)}
      sha            {:sha sha}
      :else          {:error (messages/system-t :fix/no-remote-branch {:branch branch})})))

(defn ^{:stratum 0} committed-file
  "{:file :base-text} for one blob entry {:path :oid :base} of
   `fix-objects/tree-changes`: :file a `:code/files` entry holding the
   text of blob :oid, :base-text the text of blob :base (nil when there
   is no :base). Both are read and checked (`fix-objects/blob-text`).
   Nil when either cannot be."
  [worktree-path git-env {:keys [path oid base]}]
  (let [content   (fix-objects/blob-text worktree-path git-env oid)
        base-text (when base (fix-objects/blob-text worktree-path git-env base))]
    (when (and content (or (nil? base) base-text))
      {:file      {:path path :content content :action :modify}
       :base-text base-text})))

(defn ^{:stratum 0} push-objects
  "The objects, as [type id], that a push of commit `sha` on commit `base`
   reads, with base listed as shallow: both commits, and each tree and
   blob `entries` (`fix-objects/tree-changes`) names on either side."
  [sha base entries]
  (->> (concat [[git-object/commit-type-name sha] [git-object/commit-type-name base]]
               (for [entry entries
                     id    [(:oid entry) (:base entry)]
                     :when id]
                 [(:type entry) id]))
       distinct
       vec))

(defn ^{:stratum 0} write-store!
  "Fill `dir`, a new directory, as the store a push reads: checked
   copies of `objects` ([type id], `push-objects`) in <dir>/objects
   (`fix-objects/copy-object!`), and <dir>/shallow listing the commits
   `shallow`, the pushed commit's parents, so that git reads no parent of
   theirs. Returns {:objects :shallow}, the store
   `release/push-commit!` takes; nil when a write or a copy fails."
  [dir worktree-path git-env shallow objects]
  (let [store {:objects (str (fs/path dir "objects")) :shallow (str (fs/path dir "shallow"))}]
    (when (and (try+ (fs/create-dirs (:objects store))
                     (spit (:shallow store) (str/join (map #(str % "\n") shallow)))
                     true
                     (catch Exception _ nil))
               (every? (partial fix-objects/copy-object! worktree-path git-env (:objects store)) objects))
      store)))

(defn ^{:stratum 0} base-texts
  "The path of each of `files`, `committed-file` results, mapped to its
   :base-text, for those that have one."
  [files]
  (into {} (for [{:keys [file base-text]} files
                 :when base-text]
             [(:path file) base-text])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} commit-changes
  "{:entries :objects} for commit `sha` against commit `base`, both read
   and checked (`fix-objects/read-commit`): :entries what
   `fix-objects/tree-changes` lists from base's tree to sha's, :objects
   what a push of `sha` reads (`push-objects`). Nil when a commit or a
   tree cannot be read and checked."
  [worktree-path git-env base sha]
  (let [base-tree (:tree (fix-objects/read-commit worktree-path git-env base))
        fix-tree  (:tree (fix-objects/read-commit worktree-path git-env sha))
        entries   (when (and base-tree fix-tree)
                    (fix-objects/tree-changes worktree-path git-env base-tree fix-tree ""))]
    (when entries
      {:entries entries
       :objects (push-objects sha base entries)})))

(defn ^{:stratum 1} git-output
  "`git-out`, trimmed."
  [worktree-path git-env & args]
  (some-> (apply git-out worktree-path git-env args) str/trim))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} commit-files
  "{:files :base-texts :objects} for commit `sha` against `base`. :files
   are the files it adds or changes, as `:code/files` entries holding the
   committed content, which is what the branch holds on origin after a
   push of `sha`, for the fix gates to read. :base-texts maps each of
   their paths that `base` holds a file at to that file's text, for the
   gates to measure from. :objects are what a push of `sha` reads, as
   [type id] (`push-objects`), for the push's own object directory.
   Every commit, tree and blob is read and checked by `fix-objects`, and
   the trees are compared there (`fix-objects/tree-changes`), not by git:
   git would show the bytes a process that writes the git dir stored
   under an id, so a forged blob could show the gates a clean file the
   push sends with a credential, or a base that already holds the
   credential. Each entry is read by the id its tree names, so two
   entries of one name are both read; a changed gitlink makes the commit
   unreadable. Deleted files are left out. Nil when an object cannot be
   read and checked."
  [worktree-path git-env base sha]
  (let [{:keys [entries objects]} (commit-changes worktree-path git-env base sha)
        blobs (filter (comp #{git-object/blob-type-name} :type) entries)
        files (mapv (partial committed-file worktree-path git-env) blobs)]
    (when (and entries (every? some? files))
      {:files      (mapv :file files)
       :base-texts (base-texts files)
       :objects    objects})))

(defn ^{:stratum 2} state
  "{:head :ref :branch}: the commit HEAD names, the ref HEAD names
   (\"HEAD\" when detached), and the commit `branch`, the PR branch,
   names (nil when there is no such branch). All three: the
   fix is committed onto whatever HEAD names, and a session can detach
   HEAD and then move the branch. Nil when git cannot read HEAD."
  [worktree-path git-env branch]
  (when-let [[head ref] (some-> (git-output worktree-path git-env "rev-parse" "HEAD^{commit}"
                                            "--symbolic-full-name" "HEAD")
                                str/split-lines)]
    {:head head
     :ref ref
     :branch (when-not (str/blank? branch)
               (git-output worktree-path git-env "rev-parse" "--verify" "--quiet"
                           (str "refs/heads/" branch "^{commit}")))}))

(defn ^{:stratum 2} new-commits
  "The commits the refs of state `after` reach and those of state
   `before` do not, oldest first; [] when git cannot list them."
  [worktree-path git-env before after]
  (let [tips (fn [s] (remove nil? [(:head s) (:branch s)]))]
    (or (some->> (apply git-output worktree-path git-env "rev-list" "--reverse"
                        (concat (tips after) ["--not"] (tips before)))
                 str/split-lines
                 (remove str/blank?)
                 vec)
        [])))

(defn ^{:stratum 2} unpushable-commits
  "Nil when commit `sha` is one commit whose only parent is `base`, so a
   push of it carries nothing but `sha` on top of `base`. The parents are
   read from the commit object's own bytes, checked against its id
   (`fix-objects/read-commit`). Otherwise the commits from `base` to
   `sha`, oldest first, or [sha] when git lists none."
  [worktree-path git-env base sha]
  (let [parents (:parents (fix-objects/read-commit worktree-path git-env sha))]
    (when-not (= [base] parents)
      (or (some->> (git-output worktree-path git-env "rev-list" "--reverse" (str base ".." sha))
                   str/split-lines
                   (remove str/blank?)
                   not-empty
                   vec)
          [sha]))))
