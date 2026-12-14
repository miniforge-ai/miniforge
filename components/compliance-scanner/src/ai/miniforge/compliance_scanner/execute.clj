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

   Layer 0: Patching a rule's files; writing its PR doc; committing them
            and opening the PR, or discarding the patches
   Layer 1: Per-rule fix, commit, and PR orchestration
   Layer 2: Top-level execute! entry point"
  (:require [ai.miniforge.anomaly.interface                  :as anomaly]
            [ai.miniforge.compliance-scanner.execute-git    :as git]
            [ai.miniforge.compliance-scanner.execute-patch  :as patch]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc]
            [clojure.java.shell                              :as shell]
            [clojure.string                                  :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} patch-tasks!
  "Patch each task's file with its auto-fixable violations. Returns
   `{:patched [{:file f :violations [...]}] :refused [<anomaly> ...]}`; a
   refused file was not patched. :violations holds only the violations that
   changed the file, and a file none of them changed is left out, so a
   skipped violation is not counted as fixed."
  [repo-path tasks]
  (reduce (fn [acc task]
            (let [file   (get task :task/file)
                  viols  (filterv :auto-fixable? (get task :task/violations))
                  result (patch/patch-file! repo-path file viols)]
              (cond
                (anomaly/anomaly? result) (update acc :refused conj result)
                (seq result)              (update acc :patched conj {:file file :violations result})
                :else                     acc)))
          {:patched [] :refused []}
          tasks))

(defn- ^{:stratum 0} write-rule-pr-doc!
  "Write the PR doc for `patched`, one `{:file f :violations [...]}` per
   patched file. Returns its path, or the anomaly `pr-doc/write-pr-doc!`
   returns when it wrote nothing, such as for a path through a link."
  [repo-path branch category title patched]
  (let [auto-violations (vec (mapcat :violations patched))
        content         (pr-doc/build-pr-doc branch category title (mapv :file patched)
                                             (count auto-violations) auto-violations)]
    (pr-doc/write-pr-doc! repo-path (pr-doc/pr-doc-filename category title) content)))

(defn- ^{:stratum 0} discard-patches!
  "Check each file in `patched` out again from the index, so the fixes of
   a rule that opens no PR are not carried, uncommitted, onto the next
   rule's branch."
  [repo-path patched]
  (apply git/git! repo-path "checkout" "--" (mapv :file patched)))

(defn- ^{:stratum 0} commit-and-open-pr!
  "Commit `patched`, one `{:file f :violations [...]}` per patched file,
   with the PR doc at `pr-doc-path` on `branch`, push the branch and open a
   PR. Returns `{:pr-url :pr-doc :violations-fixed :files-changed}`."
  [repo-path branch category title patched pr-doc-path]
  (let [pr-title         (str "fix: [" category "] " title " compliance pass")
        patched-files    (mapv :file patched)
        violations-fixed (count (mapcat :violations patched))
        all-files        (conj patched-files pr-doc-path)]
    ;; Stage changed files + PR doc
    (apply git/git! repo-path "add" all-files)
    ;; Commit — skip pre-commit hook; changes are mechanically verified by the scanner.
    ;; Signing off for this commit only (1Password agent blocks in subprocess
    ;; contexts). `-c`, not `git config`: a config write lands in the shared
    ;; config of the user's checkout and turns signing off for every commit there.
    (git/git! repo-path "-c" "commit.gpgsign=false" "commit" "--no-verify" "-m"
              (str "fix: [" category "] " title " compliance pass ("
                   (count patched-files) " file" (when (> (count patched-files) 1) "s") ")"))
    ;; Push (force-with-lease in case branch already exists from a prior run)
    (git/git! repo-path "push" "origin"
              (str branch ":refs/heads/" branch) "--force-with-lease")
    ;; Create PR via gh CLI
    (let [pr-body   (pr-doc/build-pr-body category title violations-fixed
                                          (count patched-files) pr-doc-path)
          pr-result (shell/sh "gh" "pr" "create"
                              "--base"  "main"
                              "--head"  branch
                              "--title" pr-title
                              "--body"  pr-body
                              :dir repo-path)]
      {:pr-url           (str/trim (:out pr-result))
       :pr-doc           pr-doc-path
       :violations-fixed violations-fixed
       :files-changed    (count patched-files)})))

;------------------------------------------------------------------------------ Layer 1

;; Per-rule fix, commit, and PR
(defn- ^{:stratum 1} fix-and-pr-for-rule!
  "Create a branch, apply auto-fixable fixes, write PR doc, commit, push, and open a PR.
   Returns a result map with :branch, :pr-url, :violations-fixed, :files-changed, :pr-doc
   and :files-refused, the anomaly of each file not patched because it is, or
   sits under, a symbolic link, or could not be read or written. A refused
   file, or one none of whose fixes applied, is not staged or counted, and
   when no file is patched no commit, push or PR is made. When the PR doc
   is not written, its anomaly joins :files-refused, the patched files are
   checked out again, and no commit, push or PR is made, so nothing is
   counted as fixed."
  [repo-path rule-id category title tasks]
  (let [branch (git/branch-slug category title)]
    (git/reset-to-origin-main! repo-path)
    (git/create-rule-branch! repo-path branch)
    (let [auto-tasks  (filter #(some :auto-fixable? (get % :task/violations)) tasks)
          {:keys [patched refused]} (patch-tasks! repo-path auto-tasks)
          pr-doc-path (when (seq patched) (write-rule-pr-doc! repo-path branch category title patched))
          doc-refused (when (anomaly/anomaly? pr-doc-path) pr-doc-path)
          refusals    (cond-> refused doc-refused (conj doc-refused))]
      (when doc-refused
        (discard-patches! repo-path patched))
      (merge {:rule/id          rule-id
              :branch           branch
              :violations-fixed 0
              :files-changed    0
              :files-refused    refusals}
             (when (string? pr-doc-path)
               (commit-and-open-pr! repo-path branch category title patched pr-doc-path))))))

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
   refusals are counted."
  [plan repo-path]
  (let [dag-tasks  (get plan :dag-tasks [])
        auto-tasks (filter #(some :auto-fixable? (get % :task/violations)) dag-tasks)
        by-rule    (group-by :task/rule-id auto-tasks)]
    (if (empty? by-rule)
      {:prs [] :violations-fixed 0 :files-changed 0 :files-refused []}
      (let [outcomes (mapv (fn [[rule-id tasks]]
                             (let [first-v (first (get (first tasks) :task/violations []))]
                               (fix-and-pr-for-rule! repo-path rule-id
                                                     (get first-v :rule/category "0")
                                                     (get first-v :rule/title (name rule-id))
                                                     tasks)))
                           by-rule)]
        {:prs              (filterv :pr-url outcomes)
         :violations-fixed (transduce (map :violations-fixed) + 0 outcomes)
         :files-changed    (transduce (map :files-changed)    + 0 outcomes)
         :files-refused    (into [] (mapcat :files-refused) outcomes)}))))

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
