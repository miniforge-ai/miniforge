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
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.process :as process]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-out
  "Stdout of `git args` run in `worktree-path` with `git-env` as its whole
   environment, or nil when git fails or cannot start. Objects are read
   as the fix's push reads them (`release/pinned-object-args` and
   `release/pinned-object-env`): no replace ref, graft, commit-graph file
   or pack bitmap changes a commit's parents or files. No hooks-directory
   hook or fsmonitor runs (`git-dir/hooks-disabled-args`)."
  [worktree-path git-env & args]
  (let [env                (merge git-env release/pinned-object-env)
        {:keys [exit out]} (try+ (apply process/sh {:dir (str worktree-path) :env env}
                                        "git" (concat release/pinned-object-args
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

(def ^{:stratum 0} file-modes
  "The tree entry modes of a file: regular, executable and symbolic link."
  #{"100644" "100755" "120000"})

(defn ^{:stratum 0} raw-entry
  "{:path :mode :oid} of one `git diff-tree -z --raw` record: `header`
   (`:<old-mode> <new-mode> <old-id> <new-id> <status>`) and `path`;
   :mode and :oid are its new side's."
  [[header path]]
  (let [[_old-mode new-mode _old-id new-id] (str/split (subs header 1) #" ")]
    {:path path
     :mode new-mode
     :oid  new-id}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} git-output
  "`git-out`, trimmed."
  [worktree-path git-env & args]
  (some-> (apply git-out worktree-path git-env args) str/trim))

(defn ^{:stratum 1} committed-file
  "A commit's tree entry `path` -> `oid`, as a `:code/files` entry
   holding that object's content. :content is nil when git cannot read
   the object, when `mode` is not a file's (`file-modes`; a gitlink can
   name a blob), or when the object is not a blob: `cat-file blob` would
   read the blob an annotated tag points at, while the push sends the
   tag."
  [worktree-path git-env {:keys [path mode oid]}]
  (let [blob?   (and (contains? file-modes mode)
                     (= "blob" (some-> (git-out worktree-path git-env "cat-file" "-t" oid) str/trim)))
        content (when blob?
                  (git-out worktree-path git-env "cat-file" "blob" oid))]
    {:path    path
     :content content
     :action  :modify}))

;------------------------------------------------------------------------------ Layer 2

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

(defn ^{:stratum 2} commit-files
  "The files commit `sha` adds or changes against `base`, as `:code/files`
   entries holding the committed content: what a push of `sha` sends, for
   the fix gates to read. Each entry is read by the object id the tree
   names (`diff-tree --raw`), not looked up by path: a lookup can land on
   another entry of the same name, as when a tree holds two or, on macOS,
   two Unicode forms of one name. Every gitlink is listed
   (`--ignore-submodules=none`), whatever a .gitmodules says, and makes
   the commit unreadable. Deleted files are left out. Nil when git cannot
   read one of them."
  [worktree-path git-env base sha]
  (when-let [out (git-out worktree-path git-env "diff-tree" "-r" "-z" "--raw" "--no-renames"
                          "--ignore-submodules=none" "--diff-filter=d" base sha)]
    (let [files (mapv (comp (partial committed-file worktree-path git-env) raw-entry)
                      (partition 2 (str/split out #"\u0000")))]
      (when (every? :content files)
        files))))

(defn ^{:stratum 2} unpushable-commits
  "Nil when commit `sha` is one commit whose only parent is `base`, so a
   push of it carries nothing but `sha` on top of `base`. The parents are
   read from the commit object (`git cat-file commit`), with objects
   pinned as in every `git-out` call. Otherwise the commits from `base`
   to `sha`, oldest first, or [sha] when git lists none."
  [worktree-path git-env base sha]
  (let [header  (some->> (git-out worktree-path git-env "cat-file" "commit" sha)
                         str/split-lines
                         (take-while seq))
        parents (keep #(second (re-matches #"parent (\S+)" %)) header)]
    (when-not (= [base] parents)
      (or (some->> (git-output worktree-path git-env "rev-list" "--reverse" (str base ".." sha))
                   str/split-lines
                   (remove str/blank?)
                   not-empty
                   vec)
          [sha]))))
