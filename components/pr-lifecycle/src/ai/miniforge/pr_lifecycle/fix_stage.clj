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
(ns ai.miniforge.pr-lifecycle.fix-stage
  "Stage and commit a fix's files under git's own index lock, so a
   failure leaves the worktree's index as it was and no concurrent git
   command can be overwritten.

   This follows git's protocol for writing an index: create
   `<gitdir>/index.lock` exclusively (another git process holding it
   makes the fix fail), copy the index into it and replace that with the
   commit HEAD names, read once (`git read-tree <head>`, which needs a
   valid index to read), stage exactly the fix's files with
   GIT_INDEX_FILE pointing at the lock file, refresh its stat data and
   build the commit from it (`commit-tree!`), move HEAD to that commit
   (`move-head!`), then rename the lock file over the index on success or
   delete it on any failure. Other git commands see the lock and wait or
   fail, as they do for git itself. A retry therefore never commits what
   an earlier attempt staged.

   The commit holds that commit's files plus the fix's and nothing else,
   unless a process that ignores the lock rewrites the lock file. When the
   index already differs from HEAD (someone staged changes in the
   worktree), the fix is refused rather than committing or discarding
   them.

   No call inherits the variables that bind git to a repository
   (`release/repository-env-vars`: GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE
   and the rest), so every command acts on the worktree it runs in. The
   preflight then sets GIT_INDEX_FILE to `<gitdir>/index`, the index this
   replaces, and staging and the commit set it to the lock file.

   The git dir comes from `git rev-parse --absolute-git-dir`, so a relative
   worktree path and a linked worktree both resolve to the right index.
   Every git command here but the one that finds the git dir
   (`index-paths`, which reads no object and runs no hook) runs with the
   hooks directory turned off (`git-dir/hooks-disabled-args`; `git add`
   can run post-index-change) and with objects pinned as the push reads them
   (`release/pinned-object-args`), so HEAD's tree is the one the push
   sends; staging uses literal pathspecs, so a name with glob
   characters stages only itself. Every git command runs under
   `bounded-git-config/timeout-ms` (`bounded-git/run`): one past it, as on
   a FIFO, is killed and its step fails. The commit steps return dag results."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} error-text
  "The message of `t`, or its class when it has none (an
   InterruptedException), so a caught failure is never read as nil, the
   result of a step that succeeded."
  [^Throwable t]
  (or (ex-message t) (str t)))

(defn ^{:stratum 0} commit-of
  "Names commit `sha` and nothing else: git takes a bare id for a branch
   when one has that name."
  [sha]
  (str sha "^{commit}"))

(defn ^{:stratum 0} branch-ref
  "The full name of `branch`, which git reads as no option and no path."
  [branch]
  (str "refs/heads/" branch))

(def ^{:stratum 0} fix-git-args
  "Global git options for every call here: objects pinned as the push
   reads them, the fix path's hooks-disabled options, and no bundle that
   the config names, from which a fetch would make refs."
  (conj (into release/pinned-object-args git-dir/hooks-disabled-args) "-c" "fetch.bundleURI="))

(defn ^{:stratum 0} check-hooks
  "dag/ok when the config of `worktree-path` defines no hook, else dag/err
   :push-failed. `release/push-commit!` refuses one too, but such a hook
   runs whatever `git-dir/hooks-disabled-args` say, so a caller that runs
   git before that push checks first."
  [worktree-path]
  (if-let [{:keys [error]} (release/config-hooks-failure worktree-path git-dir/hooks-disabled-args)]
    (dag/err :push-failed error {:outcome-unknown? false})
    (dag/ok worktree-path)))

(defn ^{:stratum 0} git-env
  "`environment` (a map) without the variables that bind git to a
   repository, plus `release/pinned-object-env`, with GIT_INDEX_FILE set
   to `index` when given, for one git call."
  [environment index]
  (cond-> (merge (release/without-repository-env environment) release/pinned-object-env)
    index (assoc "GIT_INDEX_FILE" (str index))))

(defn ^{:stratum 0} discard-index!
  "Release the lock of a `stage-files!` result without touching the index."
  [{:keys [lock]}]
  (when lock
    (io/delete-file lock true)))

(defn ^{:stratum 0} failure-text
  "The message of a dag/err result."
  [result]
  (:anomaly/message (dag/unwrap-anomaly result)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} commit-object
  "`git` is a fn of git's arguments returning a dag result of its output
   (`git-result`). Returns dag/ok {:commit-sha :parent}, or dag/err
   :commit-failed with git's own error."
  [git tree parent sign message]
  (let [built (apply git (concat ["commit-tree" tree "-p" parent] sign ["-m" message]))
        sha   (dag/unwrap-or built nil)]
    (if (dag/ok? built)
      (dag/ok {:commit-sha sha :parent parent})
      (dag/err :commit-failed (messages/system-t :fix/commit-tree-failed {:error (failure-text built)})))))

(defn ^{:stratum 1} abandon-index!
  "Release the lock of a `stage-files!` result (`discard-index!`) and
   return `result`, the failure of a step after staging."
  [staged result]
  (discard-index! staged)
  result)

(defn ^{:stratum 1} index-paths
  "`{:index :lock}`: absolute paths of the index git uses in
   `worktree-path` and of its lock file, from `git rev-parse
   --absolute-git-dir`; nil when git cannot say."
  [worktree-path environment]
  (let [r (bounded-git/run worktree-path (git-env environment nil) ["rev-parse" "--absolute-git-dir"])]
    (when (zero? (:exit r))
      (let [git-dir (str/trim-newline (str (:out r)))]
        {:index (str (io/file git-dir "index"))
         :lock  (str (io/file git-dir "index.lock"))}))))

(defn ^{:stratum 1} git-exit
  "Exit code of `git <fix-git-args> <args>` in `worktree-path`, with
   GIT_INDEX_FILE set to `index`; 124 at the deadline and
   `release/interrupted-exit-code` on an interrupt (`bounded-git/run`)."
  [worktree-path environment index args]
  (:exit (bounded-git/run worktree-path (git-env environment index) (concat fix-git-args args))))

(defn ^{:stratum 1} git-result
  "`git <fix-git-args> <args>` in `worktree-path`, with GIT_INDEX_FILE
   set to `index` when given: dag/ok of its trimmed stdout, or dag/err
   :git-failed with its trimmed stderr, redacted."
  [worktree-path environment index & args]
  (let [r (bounded-git/run worktree-path (git-env environment index) (concat fix-git-args args))]
    (if (zero? (:exit r))
      (dag/ok (str/trim (str (:out r))))
      (dag/err :git-failed (redaction/redact (str/trim (str (:err r))))))))

(defn ^{:stratum 1} stage-file!
  "Stage one fix file into the index at `index`: `git add` for a write,
   `git rm --cached --ignore-unmatch` for a delete (a no-op when git never
   tracked it). Returns nil, or an error message."
  [worktree-path environment index {:keys [path action]}]
  (let [args (if (= :delete action)
               ["rm" "--cached" "--quiet" "--ignore-unmatch" "--" path]
               ["add" "--" path])
        r    (bounded-git/run worktree-path (git-env environment index)
                             (concat fix-git-args ["--literal-pathspecs"] args))]
    (when-not (zero? (:exit r))
      (str path ": " (str/trim (str (:err r)))))))

(defn ^{:stratum 1} install-index!
  "Rename the lock file of a `stage-files!` result over the index, after
   the commit from it succeeded; that releases the lock. Returns nil, or
   an error message (the lock is then deleted)."
  [{:keys [index lock] :as staged}]
  (try+
   (java.nio.file.Files/move (.toPath (io/file lock)) (.toPath (io/file index))
                             (into-array java.nio.file.CopyOption
                                         [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                          java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
   nil
   (catch Exception e
     (discard-index! staged)
     (error-text e))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stage-files!
  "Take git's index lock in `worktree-path`, fill it from the commit HEAD
   names, read once as `:head`, and stage `files` (an artifact's
   `:code/files`: `:path`, `:action`) into the lock file. Refuses when the
   index already has staged changes. Returns `{:index :lock :head}` with
   the lock held, for the commit (GIT_INDEX_FILE = `:lock`, parent
   `:head`) and then `install-index!` or `discard-index!`; or
   `{:error msg}` with the lock released, or never taken when another
   process holds it. The index itself is not written. `environment`
   defaults to this process's."
  ([worktree-path files]
   (stage-files! worktree-path files (System/getenv)))
  ([worktree-path files environment]
   (try+
    (if-let [{:keys [index lock] :as paths} (index-paths worktree-path environment)]
      (cond
        (not (.exists (io/file index)))
        {:error "the worktree has no index"}

        (not (try+ (java.nio.file.Files/createFile (.toPath (io/file lock))
                                                   (make-array java.nio.file.attribute.FileAttribute 0))
                   true
                   (catch java.nio.file.FileAlreadyExistsException _ false)))
        {:error (str lock " exists: another git process is using the index")}

        :else
        (try+
         (let [git   (partial git-result worktree-path environment index)
               head  (dag/unwrap-or (git "rev-parse" "--verify" "HEAD^{commit}") nil)
               diff  (when head
                       (git-exit worktree-path environment index ["diff-index" "--cached" "--quiet" head "--"]))
               error (cond
                       (nil? head)
                       (messages/system-t :fix/stage-head-unreadable)

                       (= 1 diff)
                       (str "the index already has staged changes; the fix loop commits only"
                            " its own files and will not include or discard them")

                       (not (zero? diff))
                       (messages/system-t :fix/index-uncompared)

                       :else
                       (do (io/copy (io/file index) (io/file lock))
                           (if (zero? (git-exit worktree-path environment lock ["read-tree" head]))
                             (some #(stage-file! worktree-path environment lock %) files)
                             (messages/system-t :fix/index-unfilled))))]
           (if error
             (do (discard-index! paths)
                 {:error error})
             (assoc paths :head head)))
         (catch Exception e
           (discard-index! paths)
           {:error (error-text e)})
         (catch map? _
           (discard-index! paths)
           {:error (error-text (:throwable &throw-context))})))
      {:error "git cannot locate the worktree's git dir"})
    (catch Exception e
      {:error (error-text e)})
    (catch map? _
      {:error (error-text (:throwable &throw-context))}))))

(defn ^{:stratum 2} commit-tree!
  "Build one commit from the lock file of a `stage-files!` result on its
   `:head`, the commit HEAD named when the lock was filled, with `message`
   redacted (`git commit-tree`), and leave HEAD where it is; a HEAD moved
   since then makes `move-head!` fail. Its id is the one commit-tree
   prints, not one read back from a ref that a process outside the fix
   loop could move. It first refreshes the lock file's stat data (`git
   update-index -q --refresh`), as `git commit` refreshes the index; that
   changes no entry's id. The commit is what `git commit` would make from
   that index: author and committer from the same environment and config,
   and signed when commit.gpgSign is set. No hook from a hooks directory
   runs. A tree equal to its parent's is refused,
   as `git commit` refuses to commit nothing, and so is a commit.gpgSign
   git cannot read as a boolean. Unlike `git commit`, the message is
   recorded as given (no commit.cleanup), CHERRY_PICK_HEAD gives no
   author, MERGE_HEAD gives no second parent, and a merge in progress
   stays in progress: MERGE_HEAD and its companions are left for the
   operator.
   Returns dag/ok {:commit-sha :parent}, or dag/err :commit-failed."
  [worktree-path environment {:keys [lock head]} message]
  (try+
   (let [git        (partial git-result worktree-path environment lock)
         refreshed  (git "update-index" "-q" "--refresh")
         written    (git "write-tree")
         tree       (dag/unwrap-or written nil)
         signing    (git "config" "--type=bool" "--default" "false" "--get" "commit.gpgsign")
         sign       (when (= "true" (dag/unwrap-or signing nil)) ["-S"])
         head-read  (git "rev-parse" "--verify" (str head "^{tree}"))
         head-tree  (dag/unwrap-or head-read nil)
         tree-error (some failure-text (remove dag/ok? [refreshed written head-read]))]
     (cond
       tree-error
       (dag/err :commit-failed (messages/system-t :fix/tree-unwritable {:error tree-error}))

       (dag/err? signing)
       (dag/err :commit-failed (messages/system-t :fix/signing-unreadable {:error (failure-text signing)}))

       (= tree head-tree)
       (dag/err :commit-failed (messages/system-t :fix/nothing-to-commit))

       :else
       (commit-object git tree head sign (redaction/redact message))))
   (catch Exception e
     (dag/err :commit-failed (error-text e)))
   (catch map? _
     (dag/err :commit-failed (error-text (:throwable &throw-context))))))

(defn ^{:stratum 2} move-head!
  "Point HEAD (the branch it names, or HEAD itself when detached) at the
   commit of a `commit-tree!` result, only while HEAD still names that
   commit's parent: `git update-ref HEAD <commit> <parent>`, which git
   checks under the ref's lock. Returns dag/ok of `built`, or dag/err
   :commit-failed with git's own error when HEAD moved or git failed."
  [worktree-path environment {:keys [commit-sha parent] :as built}]
  (try+
   (let [moved (git-result worktree-path environment nil
                           "update-ref" "-m" (messages/system-t :fix/head-reflog)
                           "HEAD" commit-sha parent)]
     (if (dag/ok? moved)
       (dag/ok built)
       (dag/err :commit-failed (messages/system-t :fix/head-not-recorded
                                                  {:parent parent :sha commit-sha :error (failure-text moved)}))))
   (catch Exception e
     (dag/err :commit-failed (error-text e)))
   (catch map? _
     (dag/err :commit-failed (error-text (:throwable &throw-context))))))
