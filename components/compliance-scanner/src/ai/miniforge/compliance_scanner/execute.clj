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
(ns ai.miniforge.compliance-scanner.execute
  "Apply auto-fixable violations to files and create one PR per rule.

   File patching, PR-doc rendering, semantic-repair prompts, and git
   shell primitives live in `execute-patch`, `execute-pr-doc`,
   `execute-semantic-repair`, and `execute-git` respectively (rule 210:
   a fifth real layer here is the signal to split it).

   Layer 0: Patching a rule's files; writing its PR doc; committing them,
            pushing and opening the PR, or restoring the files; refusals,
            the one when the run cannot return to where it started included
   Layer 1: Per-rule fix, commit, and PR orchestration
   Layer 2: Top-level execute! entry point"
  (:require [ai.miniforge.anomaly.interface                  :as anomaly]
            [ai.miniforge.compliance-scanner.execute-git    :as git]
            [ai.miniforge.compliance-scanner.execute-patch  :as patch]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc]
            [ai.miniforge.compliance-scanner.messages       :as msg]
            [ai.miniforge.compliance-scanner.symlink        :as symlink]
            [clojure.java.io                                 :as io]
            [clojure.java.shell                              :as shell]
            [clojure.string                                  :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} patch-tasks!
  "Patch each task's file with its auto-fixable violations. Returns
   `{:patched [{:file f :violations [...] :original s}] :refused [<anomaly> ...]
   :unrestored [<anomaly> ...]}`; a refused file was not patched.
   :violations holds only the violations that changed the file, and a file
   none of them changed is left out, so a skipped violation is not counted
   as fixed. A file HEAD does not track, after a clean tree one git
   ignores, is refused before it is read, with a `:conflict` of reason
   :not-in-head: its fix could be committed only with the file, as when the
   same rule's patch to `.gitignore` stops ignoring it, which pushes the
   file and deletes it from the tree when the run goes back to its start.
   :original is the file's text before the patch, for `restore-patched!`,
   read exactly: a file whose bytes are not UTF-8 is refused, not patched.
   A file whose patch fails with an `:io-error`, which can leave it cut
   short, gets that text written back; :unrestored holds the anomaly of
   each file not written back."
  [repo-path tasks]
  (reduce (fn [acc task]
            (let [file         (get task :task/file)
                  viols        (filterv :auto-fixable? (get task :task/violations))
                  before       (if (git/in-head? repo-path file)
                                 (symlink/read-exact-in-repo repo-path file)
                                 (anomaly/anomaly :conflict (msg/t :execute/untracked-refused {:file file})
                                                  {:file file :reason :not-in-head}))
                  result       (if (anomaly/anomaly? before) before (patch/patch-file! repo-path file viols))
                  io-failed?   (= :io-error (get-in result [:anomaly/data :reason]))
                  not-restored (when (and (string? before) io-failed?) (symlink/write-in-repo! repo-path file before))]
              (cond
                not-restored              (-> acc (update :refused conj result) (update :unrestored conj not-restored))
                (anomaly/anomaly? result) (update acc :refused conj result)
                (seq result)              (update acc :patched conj
                                                  {:file file :violations result :original before})
                :else                     acc)))
          {:patched [] :refused [] :unrestored []}
          tasks))

(defn- ^{:stratum 0} write-rule-pr-doc!
  "Write the PR doc for `patched`, one `{:file f :violations [...]}` per
   patched file, at `pr-doc-path`. Returns the path, or the anomaly
   `pr-doc/write-pr-doc!` returns when it wrote nothing, such as for a path
   through a link."
  [repo-path branch category title patched pr-doc-path]
  (let [auto-violations (vec (mapcat :violations patched))
        content         (pr-doc/build-pr-doc branch category title (mapv :file patched)
                                             (count auto-violations) auto-violations)]
    (pr-doc/write-pr-doc! repo-path pr-doc-path content)))

(defn- ^{:stratum 0} restore-patched!
  "Write each file in `patched` back to its :original text, through no
   link, so the fixes of a rule that opens no PR are not carried onto the
   next rule's branch, and uncommitted edits the file held before its patch
   are kept. Returns the anomaly of each file not restored."
  [repo-path patched]
  (into [] (keep #(symlink/write-in-repo! repo-path (:file %) (:original %))) patched))

(defn- ^{:stratum 0} doc-before
  "The text of the file at `pr-doc-path` before the run writes its PR doc
   there, for `restore-doc!`: nil when there is none, or the anomaly when
   it cannot be read exactly, as for a path that is not a regular file or
   bytes not UTF-8."
  [repo-path pr-doc-path]
  (when (.exists (io/file (str repo-path) pr-doc-path))
    (symlink/read-exact-in-repo repo-path pr-doc-path)))

(defn- ^{:stratum 0} restore-doc!
  "Put the PR doc path back as it was before the run wrote it: `before`'s
   text, which HEAD tracks, or no file when `before` is nil, so only a doc
   this run created is deleted. Written back rather than checked out, it
   does not depend on the index. The delete runs only when no link lies on
   the path (`symlink/create-refusal`): a delete follows a linked `docs` or
   `docs/pull-requests`, which the git commands give time to put in place.
   Where a directory on the path is a file, as `docs` can be, no file can
   be there and nothing is deleted (`symlink/under-a-file?`):
   `deleteIfExists` raises for that path. Any other failed delete, such as
   of a doc that cannot be stat'd, gives the anomaly. Returns the anomaly
   when it is not put back."
  [repo-path pr-doc-path before]
  (if before
    (symlink/write-in-repo! repo-path pr-doc-path before)
    (or (symlink/create-refusal repo-path pr-doc-path)
        (let [doc (io/file (str repo-path) pr-doc-path)]
          (try (when-not (symlink/under-a-file? repo-path pr-doc-path)
                 (java.nio.file.Files/deleteIfExists (.toPath doc)))
               nil
               (catch java.io.IOException e
                 (anomaly/anomaly :fault (msg/t :file/io-failed {:file pr-doc-path :error (ex-message e)})
                                  {:file pr-doc-path :reason :io-error})))))))

(defn- ^{:stratum 0} rollback-refusal
  "The `:fault` anomaly for rule `rule-id`, a fix of which was not undone:
   `execute!` runs no later rule, which could commit that fix."
  [rule-id]
  (anomaly/anomaly :fault (msg/t :execute/rollback-failed {:rule rule-id})
                   {:file "." :reason :rollback-failed :rule/id rule-id}))

(defn- ^{:stratum 0} checkout-refusal
  "The `:fault` anomaly for rule `rule-id` when git did not check out
   `ref`, as when a file the current branch ignores sits at a path `ref`
   tracks: no file is patched. `reason` is `:reset-failed` for origin/main,
   on which `execute!` stops, as git left the repo where it was, or
   `:branch-failed` for the rule's branch."
  [rule-id ref reason]
  (anomaly/anomaly :fault (msg/t :execute/checkout-failed {:rule rule-id :ref ref})
                   {:file "." :reason reason :rule/id rule-id :ref ref}))

(defn- ^{:stratum 0} halts?
  "True when rule outcome `outcome` holds a `rollback-refusal`, or a
   `checkout-refusal` for origin/main."
  [outcome]
  (boolean (some #(#{:rollback-failed :reset-failed} (get-in % [:anomaly/data :reason]))
                 (:files-refused outcome))))

(defn- ^{:stratum 0} dirty-refusal
  "The `:conflict` anomaly for a repo with uncommitted changes or untracked
   files (`git/clean-tree?`): a fix could commit them, or lose them."
  [repo-path]
  (anomaly/anomaly :conflict (msg/t :execute/dirty-tree-refused {:repo repo-path})
                   {:file "." :reason :dirty-tree}))

(defn- ^{:stratum 0} doc-exists-refusal
  "The `:conflict` anomaly for a PR doc path that holds a file HEAD does
   not track: after a clean tree, one git ignores. The run would overwrite
   it, and could not commit it."
  [pr-doc-path]
  (anomaly/anomaly :conflict (msg/t :execute/doc-exists-refused {:file pr-doc-path})
                   {:file pr-doc-path :reason :doc-exists}))

(defn- ^{:stratum 0} commit-refusal
  "The `:fault` anomaly for rule `rule-id`, whose fix git did not commit,
   as when another git process holds the index lock: no push or PR is
   made."
  [rule-id pr-doc-path]
  (anomaly/anomaly :fault (msg/t :execute/commit-failed {:rule rule-id})
                   {:file pr-doc-path :reason :commit-failed :rule/id rule-id}))

(defn- ^{:stratum 0} commit-rule!
  "Stage and commit `patched`, one `{:file f :violations [...]}` per
   patched file, and the PR doc at `pr-doc-path`, naming only those paths:
   anything else staged stays out of the PR. Each is a literal path, after
   `--` and under `--literal-pathspecs`: the scanned repo names its files,
   and a name such as `-f` or `*` would otherwise act as an option or a
   pattern. Returns :committed when git did both. When it did not, the
   index is reset to HEAD and :failed returned, or :index-left when that
   reset fails too; the files are left for `restore-patched!` and
   `restore-doc!`."
  [repo-path category title patched pr-doc-path]
  (let [files (conj (mapv :file patched) pr-doc-path)
        n     (count patched)]
    (cond
      (and (zero? (:exit (apply git/git! repo-path "--literal-pathspecs" "add" "--" files)))
           ;; Skip the pre-commit hook; changes are mechanically verified by the scanner.
           ;; Signing off for this commit only (1Password agent blocks in subprocess
           ;; contexts). `-c`, not `git config`: a config write lands in the shared
           ;; config of the user's checkout and turns signing off for every commit there.
           (zero? (:exit (apply git/git! repo-path "--literal-pathspecs" "-c" "commit.gpgsign=false"
                                "commit" "--no-verify" "-m"
                                (str "fix: [" category "] " title " compliance pass ("
                                     n " file" (when (> n 1) "s") ")")
                                "--" files))))
      :committed

      (zero? (:exit (git/git! repo-path "reset" "--quiet"))) :failed
      :else                                                  :index-left)))

(defn- ^{:stratum 0} push-and-open-pr!
  "Push `branch`, which holds rule `rule-id`'s commit of `patched`, one
   `{:file f :violations [...]}` per patched file, and the PR doc at
   `pr-doc-path`, and open a PR. Returns `{:pr-url :pr-doc
   :violations-fixed :files-changed}`, or a `:fault` anomaly, so a PR that
   was not opened is not counted: `:push-failed` when git does not push
   the branch, and `gh` is not run; `:pr-failed` when `gh pr create` prints
   no URL, or when `gh` does not start, as when it is not installed, and
   the pushed branch stays on the remote. The start failure, which
   `shell/sh` throws, is returned, so `execute!` still goes back to where
   it started."
  [repo-path rule-id branch category title patched pr-doc-path]
  (let [pr-title         (str "fix: [" category "] " title " compliance pass")
        patched-files    (mapv :file patched)
        violations-fixed (count (mapcat :violations patched))
        ;; Push (force-with-lease in case branch already exists from a prior run)
        pushed           (git/git! repo-path "push" "origin"
                                   (str branch ":refs/heads/" branch) "--force-with-lease")]
    (if-not (zero? (:exit pushed))
      (anomaly/anomaly :fault (msg/t :execute/push-failed {:rule rule-id :branch branch})
                       {:file "." :reason :push-failed :rule/id rule-id :branch branch})
      ;; Create PR via gh CLI
      (let [pr-body   (pr-doc/build-pr-body category title violations-fixed
                                            (count patched-files) pr-doc-path)
            pr-result (try
                        (shell/sh "gh" "pr" "create"
                                  "--base"  "main"
                                  "--head"  branch
                                  "--title" pr-title
                                  "--body"  pr-body
                                  :dir repo-path)
                        (catch java.io.IOException e
                          (anomaly/anomaly :fault (msg/t :execute/pr-not-started
                                                         {:rule rule-id :branch branch :error (ex-message e)})
                                           {:file "." :reason :pr-failed :rule/id rule-id :branch branch})))
            pr-url    (when-not (anomaly/anomaly? pr-result) (str/trim (str (:out pr-result))))]
        (cond
          (anomaly/anomaly? pr-result) pr-result
          (str/blank? pr-url)
          (anomaly/anomaly :fault (msg/t :execute/pr-failed {:rule rule-id :branch branch})
                           {:file "." :reason :pr-failed :rule/id rule-id :branch branch})
          :else
          {:pr-url           pr-url
           :pr-doc           pr-doc-path
           :violations-fixed violations-fixed
           :files-changed    (count patched-files)})))))

(defn- ^{:stratum 0} return-refusal
  "The `:fault` anomaly when the run could not switch `repo-path` back to
   `start`, the `git/start-ref` it began on: the repo is left on the last
   rule's branch."
  [repo-path start]
  (anomaly/anomaly :fault (msg/t :execute/return-failed {:repo repo-path :ref (get start 1 "HEAD")})
                   {:file "." :reason :return-failed :start start}))

(defn ^{:stratum 0} return-failed?
  "True when `refusal` is the one `return-refusal` makes."
  [refusal]
  (= :return-failed (get-in refusal [:anomaly/data :reason])))

;------------------------------------------------------------------------------ Layer 1

;; Per-rule fix, commit, and PR
(defn- ^{:stratum 1} fix-and-pr-for-rule!
  "Create a branch, apply auto-fixable fixes, write PR doc, commit, push, and open a PR.
   Returns a result map with :branch, :pr-url, :violations-fixed, :files-changed, :pr-doc
   and :files-refused, the anomaly of each file not patched because it is, or
   sits under, a symbolic link, or could not be read or written. A refused
   file, or one none of whose fixes applied, is not staged or counted, and
   when no file is patched no commit, push or PR is made. The PR doc's path
   is checked before any file is patched: when it may not be written
   (`symlink/create-refusal`), as through a link or where something that
   is not a regular file, such as a FIFO, is there, or when it holds a file
   that cannot be read or one HEAD does not track (`doc-exists-refusal`),
   its anomaly joins :files-refused and no file is patched. When the write itself fails after
   patching, or git does not commit the fix (`commit-rule!`), its anomaly
   joins :files-refused and each
   patched file is restored (`restore-patched!`), and after a failed write
   or commit the PR doc path too (`restore-doc!`, from `doc-before`): a
   write can fail part way, after truncating the doc. A file not
   restored is refused too, and it or an index git did not reset adds a
   `rollback-refusal` on which `execute!` stops. Either way no push or PR
   is made, so nothing is counted as fixed. A branch git did not push, or
   whose PR `gh pr create` did not open, adds its refusal and counts
   nothing. A file whose patch write fails is written back (`patch-tasks!`),
   and one not written back adds the `rollback-refusal` too. When git does
   not check out origin/main or the rule's branch, its `checkout-refusal`
   is the only refusal and nothing is patched."
  [repo-path rule-id category title tasks]
  (let [branch  (git/branch-slug category title)
        unmoved (cond
                  (not (git/reset-to-origin-main! repo-path))
                  (checkout-refusal rule-id "origin/main" :reset-failed)

                  (not (git/create-rule-branch! repo-path branch))
                  (checkout-refusal rule-id branch :branch-failed))]
    (if unmoved
      {:rule/id rule-id :branch branch :violations-fixed 0 :files-changed 0 :files-refused [unmoved]}
      (let [pr-doc-path (pr-doc/pr-doc-filename category title)
            created     (symlink/create-refusal repo-path pr-doc-path)
            before      (when-not created (doc-before repo-path pr-doc-path))
            unwritable  (or created
                            (when (anomaly/anomaly? before) before)
                            (when (and before (not (git/in-head? repo-path pr-doc-path)))
                              (doc-exists-refusal pr-doc-path)))
            auto-tasks  (when-not unwritable (filter #(some :auto-fixable? (get % :task/violations)) tasks))
            {:keys [patched refused] left :unrestored} (patch-tasks! repo-path auto-tasks)
            written     (when (seq patched)
                          (write-rule-pr-doc! repo-path branch category title patched pr-doc-path))
            doc-refused (or unwritable (when (anomaly/anomaly? written) written))
            commit      (when (string? written) (commit-rule! repo-path category title patched pr-doc-path))
            committed?  (= :committed commit)
            failed      (or doc-refused (when (and commit (not committed?)) (commit-refusal rule-id pr-doc-path)))
            attempted?  (or commit (anomaly/anomaly? written))
            unrestored  (into left (when failed
                                     (cond-> (restore-patched! repo-path patched)
                                       attempted? (into (keep identity) [(restore-doc! repo-path pr-doc-path before)]))))
            halted?     (or (seq unrestored) (= :index-left commit))
            opened      (when committed?
                          (push-and-open-pr! repo-path rule-id branch category title patched pr-doc-path))
            refusals    (cond-> (into refused unrestored)
                          failed                    (conj failed)
                          halted?                   (conj (rollback-refusal rule-id))
                          (anomaly/anomaly? opened) (conj opened))]
        (merge {:rule/id          rule-id
                :branch           branch
                :violations-fixed 0
                :files-changed    0
                :files-refused    refusals}
               (when-not (anomaly/anomaly? opened) opened))))))

;------------------------------------------------------------------------------ Layer 2

;; Top-level entry point
(defn ^{:stratum 2} execute!
  "Apply all auto-fixable violations and create one PR per rule.

   Reads DAG tasks from plan, groups by :task/rule-id, and for each rule
   with auto-fixable violations: creates a branch, patches files, commits,
   pushes, and opens a GitHub PR.

   Arguments:
   - plan      - Plan map with :dag-tasks
   - repo-path - string path to the repo/worktree root

   Returns map with :prs (vector), :violations-fixed (int), :files-changed (int)
   and :files-refused, the anomaly of each file not patched because it is, or
   sits under, a symbolic link, or could not be read or written, and of each
   PR doc not written for the same reasons or because its path leaves the
   repo. :prs holds the result of each rule that opened a PR; a rule with no
   file patched, because each was refused or none of its fixes applied, or
   whose PR doc was not written, opened none and is left out, though its
   refusals are counted. When the tree holds uncommitted changes or
   untracked files (`git/clean-tree?`), no rule is run and :files-refused
   holds only the `dirty-refusal`. A rule whose fix was not undone, or for
   which git did not check out origin/main, ends the run (`halts?`).

   Each rule runs on its own branch from origin/main. When the rules are
   done, the repo is switched back to the branch or commit it started on
   (`git/start-ref`). When that fails, :files-refused ends with a
   `:return-failed` anomaly and the repo is left on the last rule's branch."
  [plan repo-path]
  (let [dag-tasks  (get plan :dag-tasks [])
        auto-tasks (filter #(some :auto-fixable? (get % :task/violations)) dag-tasks)
        by-rule    (group-by :task/rule-id auto-tasks)]
    (cond
      (empty? by-rule)
      {:prs [] :violations-fixed 0 :files-changed 0 :files-refused []}

      (not (git/clean-tree? repo-path))
      {:prs [] :violations-fixed 0 :files-changed 0 :files-refused [(dirty-refusal repo-path)]}

      :else
      (let [start    (git/start-ref repo-path)
            outcomes (reduce (fn [acc [rule-id tasks]]
                               (let [first-v (first (get (first tasks) :task/violations []))
                                     outcome (fix-and-pr-for-rule! repo-path rule-id
                                                                   (get first-v :rule/category "0")
                                                                   (get first-v :rule/title (name rule-id))
                                                                   tasks)]
                                 (cond-> (conj acc outcome) (halts? outcome) reduced)))
                             [] by-rule)
            returned (and start (git/return-to! repo-path start))]
        {:prs              (filterv :pr-url outcomes)
         :violations-fixed (transduce (map :violations-fixed) + 0 outcomes)
         :files-changed    (transduce (map :files-changed)    + 0 outcomes)
         :files-refused    (cond-> (into [] (mapcat :files-refused) outcomes)
                             (not returned) (conj (return-refusal repo-path start)))}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (patch/patch-file-content
   "(get m :timeout 5000)"
   [{:rule/id :std/clojure :line 1
     :current "(or (:timeout m) 5000)" :suggested "(get m :timeout 5000)"
     :auto-fixable? true}])

  (patch/patch-file-content
   "# My Doc\n\nSome content.\n"
   [{:rule/id :std/header-copyright :line 1
     :current "(missing copyright header)" :suggested nil
     :auto-fixable? true}])

  :leave-this-here)
