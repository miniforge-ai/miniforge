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
(ns ai.miniforge.pr-lifecycle.fix-objects
  "Git objects read only when their bytes hash to the id asked for, since
   `git cat-file` shows whatever bytes are stored under an id. The fix
   loop's check of its commit reads every commit, tree and blob here and
   compares them here (`git-object`), not through git; `copy-object!`
   copies them, checked, into the store the fix's push reads."
  (:require
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.git-object :as git-object]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} entry-name?
  "True when `name`, a tree entry's name as text, names one file: valid
   UTF-8 (not nil), no `/`, and not one of `git-object/reserved-names`.
   Entries with other names can share a path."
  [name]
  (and (string? name)
       (not (contains? git-object/reserved-names name))
       (not (str/includes? name "/"))))

(defn ^{:stratum 0} batch-output
  "The result of `git cat-file --batch` asked for `oid` in
   `worktree-path`, from `git-env`, objects pinned as for the fix's push
   (`release/pinned-object-args`) and hooks off
   (`git-dir/hooks-disabled-args`), its output as bytes, under
   `bounded-git-config/timeout-ms`. Nil when git cannot start; exit 124
   once the deadline killed it; :interrupted? true when interrupted, the thread's
   interrupt flag still set (`bounded-git/run`), so the next read starts
   no git."
  [worktree-path git-env oid]
  (let [env   (merge git-env release/pinned-object-env)
        args  (concat release/pinned-object-args git-dir/hooks-disabled-args ["cat-file" "--batch"])
        input (str oid "\n")]
    (try+ (bounded-git/run worktree-path env args {:in input :out :bytes})
          (catch Exception _ nil))))

(defn ^{:stratum 0} write-object!
  "Store `content`, the bytes of object `oid` of `type`, in the object
   directory `dir`, as git stores a loose object: compressed
   (`git-object/loose-object`) at <dir>/<the id's first two hex
   digits>/<the rest>. True when written; nil when it cannot be."
  [dir oid type content]
  (try+
    (let [file (fs/path dir (subs oid 0 2) (subs oid 2))]
      (fs/create-dirs (fs/parent file))
      (fs/write-bytes file (git-object/loose-object type content))
      true)
    (catch Exception _ nil)))

(defn ^{:stratum 0} unique-names?
  "True when no two of tree `entries` (`git-object/tree-records`) have
   names of the same bytes. Git writes no such tree, and its fsck refuses
   one."
  [entries]
  (= (count entries) (count (into #{} (map :key) entries))))

(defn ^{:stratum 0} base-entry
  "Base tree entry `entry` with its mode as git reads it
   (`git-object/canonical-mode`), so an entry old git wrote under 100664
   or 040000 matches the fix tree's copy, which git rewrote."
  [entry]
  (update entry :mode git-object/canonical-mode))

(defn ^{:stratum 0} base-subtree
  "The id `old`, a base tree entry, names when it is a tree; else nil."
  [old]
  (when (= git-object/tree-mode (:mode old))
    (:oid old)))

(defn ^{:stratum 0} base-blob
  "The id `old`, a base tree entry, names when it is a file; else nil."
  [old]
  (when (contains? git-object/file-modes (:mode old))
    (:oid old)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-object
  "The content of object `oid` when git reports it stored as an object of
   `type` and its bytes, as one, hash to `oid`, read with `batch-output`.
   Nil otherwise, or when git fails."
  [worktree-path git-env oid type]
  (when-let [algorithm (git-object/id-algorithm oid)]
    (let [{:keys [exit out]} (batch-output worktree-path git-env oid)
          record             (when (= 0 exit) (git-object/batch-record out))
          content            (when (= type (:type record)) (:content record))]
      (when (and content (= oid (git-object/object-id algorithm type content)))
        content))))

(defn ^{:stratum 1} entry-changes
  "The trees and files fix tree entry `entry` adds or changes against
   `old`, the base entry whose name has the same bytes (nil for none),
   under the path `prefix`, as `tree-changes` lists them: none when its
   mode and id equal `old`'s; one blob entry for a file; for a tree, what
   `walk`, `tree-changes` taking a base tree, a fix tree and a prefix,
   gives. Nil when its name is not one file's (`entry-name?`) or it is
   neither a file (`git-object/file-modes`) nor a tree
   (`git-object/tree-mode`): a gitlink, or a mode git does not write."
  [walk old prefix {:keys [mode name oid]}]
  (let [path (str prefix name)]
    (cond
      (= [mode oid] [(:mode old) (:oid old)]) []
      (not (entry-name? name))                nil
      (= git-object/tree-mode mode)           (walk (base-subtree old) oid (str path "/"))
      (contains? git-object/file-modes mode)  [{:type git-object/blob-type-name :path path :oid oid
                                                :base (base-blob old)}]
      :else                                   nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-commit
  "{:tree :parents} of commit `oid`, read and checked (`read-object`),
   or nil."
  [worktree-path git-env oid]
  (some-> (read-object worktree-path git-env oid git-object/commit-type-name) git-object/commit-links))

(defn ^{:stratum 2} blob-text
  "The text of blob `oid`, read and checked (`read-object`), or nil."
  [worktree-path git-env oid]
  (when-let [content (read-object worktree-path git-env oid git-object/blob-type-name)]
    (String. ^bytes content StandardCharsets/UTF_8)))

(defn ^{:stratum 2} copy-object!
  "Read object `oid` of `type` and check it (`read-object`), then store it
   in the object directory `dir` (`write-object!`). True when both do."
  [worktree-path git-env dir [type oid]]
  (boolean (some->> (read-object worktree-path git-env oid type) (write-object! dir oid type))))

(defn ^{:stratum 2} tree-changes
  "The trees and files tree `fix-tree` adds or changes against tree
   `base-tree` (nil for none), under the path `prefix`, as
   [{:type :path :oid :base}]: first `fix-tree` itself, a tree entry with
   :path `prefix` and :base `base-tree`; then a blob entry for each file,
   :oid the blob the fix tree names and :base the blob `base-tree` names
   at that path when it holds a file there; and a changed tree's own
   entries. Both trees are read and checked (`read-object`) and compared
   here, entry by entry (`entry-changes`), names by their bytes and
   base's modes as git reads them (`base-entry`); the fix tree's modes
   must be ones git writes. An entry whose mode and id match the base
   tree's is left out, as the remote already holds it, and so is a
   deleted one. Each fix tree entry is read by the id it names, so two
   entries of one name are both listed. Nil when a tree cannot be read
   and checked, the base tree holds two entries of one name
   (`unique-names?`), so that a fix entry has no one base entry to be
   measured from, or `entry-changes` refuses an entry."
  [worktree-path git-env base-tree fix-tree prefix]
  (let [id-bytes (quot (count fix-tree) 2)
        base-obj (when base-tree (read-object worktree-path git-env base-tree git-object/tree-type-name))
        fix-obj  (read-object worktree-path git-env fix-tree git-object/tree-type-name)
        base     (if base-tree (git-object/tree-records base-obj id-bytes) [])
        fix      (git-object/tree-records fix-obj id-bytes)
        by-key   (into {} (map (juxt :key base-entry)) base)
        walk     (partial tree-changes worktree-path git-env)
        changes  (map #(entry-changes walk (get by-key (:key %)) prefix %) fix)]
    (when (and base fix (unique-names? base) (every? some? changes))
      (into [{:type git-object/tree-type-name :path prefix :oid fix-tree :base base-tree}] cat changes))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A commit's tree and parents, from bytes that hash to its id
  (read-commit "/path/to/worktree" (release/local-git-env) "<commit id>")

  ;; The trees and files a fix commit's tree changes against base's tree
  (tree-changes "/path/to/worktree" (release/local-git-env) "<base tree id>" "<fix tree id>" "")

  ;; A checked copy of a blob in an object directory a push can read
  (copy-object! "/path/to/worktree" (release/local-git-env) "/path/to/objects" ["blob" "<blob id>"])

  :leave-this-here)
