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
(ns ai.miniforge.pr-lifecycle.fix-objects-integration-test
  "The fix loop's check of its commit reads only bytes that hash to their
   id. Other bytes stored under an id, as a loose object or as a pack
   entry another entry is a delta on, make the commit unreadable, where
   git itself shows them. Real git repositories, SHA-1 and SHA-256."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git! pushed-repo! sha1-format sha256-format]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.git-object :as git-object :refer [blob-type-name commit-type-name]]
   [ai.miniforge.pr-lifecycle.fix-objects-fixtures
    :refer [base-name-byte blob! fake-credential file-entry fix-name-byte fix-on-base! forge-loose! git-in!
            legacy-file-mode legacy-tree-mode modified overflowing-file-mode parent-line plant-pack! real-base repo!
            run-fix! tag! text-bytes token-value tree! tree-bytes tree-commit! tree-with-byte-name]]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} base-forged-after-commit-files-does-not-hide-a-credential-test
  (testing "the fix file rewritten with the credential after the gates, then base's blob of it rewritten to hold the credential once commit-files has read it: the second gate run measures from what commit-files read, so the fix is refused, and nothing is pushed"
    (let [{:keys [base worktree remote]} (pushed-repo! "fix-objects-")
          head      (git! worktree "rev-parse" "HEAD")
          base-blob (git! worktree "rev-parse" "HEAD:a.txt")
          harmless  "init\nharmless\n"
          fixed     (str "init\n" fake-credential)
          file      (str (fs/path worktree "a.txt"))
          forge!    #(forge-loose! worktree base-blob blob-type-name (text-bytes fixed))
          rewrite!  #(spit file fixed)]
      (try
        (spit file harmless)
        (let [result (run-fix! worktree [(modified "a.txt" harmless)] rewrite! forge!)]
          (is (= :fix-commit-rejected (:reason result)))
          (is (str/includes? (git! worktree "cat-file" blob-type-name base-blob) token-value) "git shows base holding it")
          (is (= head (git! remote "rev-parse" fixtures/branch))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-forged-commit-does-not-hide-its-parent-test
  (testing "the fix commit's object rewritten to name base as its parent, where its id names a commit on one that adds the credential: unpushable-commits refuses it"
    (let [dir (repo! sha1-format {"README" "readme\n"})
          env (release/local-git-env)
          base (git! dir "rev-parse" "HEAD")
          readme (git! dir "rev-parse" "HEAD:README")
          intruder (tree-commit! dir base {"README" readme "settings.txt" (blob! dir fake-credential)})
          commit (tree-commit! dir intruder {"README" readme "fix.txt" (blob! dir "fixed\n")})]
      (try
        (is (some? (fix-head/unpushable-commits dir env base commit)) "on the intruder: refused")
        (is (some? (fix-head/unpushable-commits dir env base (git! dir "commit-tree" (str commit "^{tree}")
                                                                   "-p" base "-p" intruder "-m" "fix")))
            "on base with the intruder as a second parent: refused")
        (let [text  (str/replace (git! dir "cat-file" commit-type-name commit) (parent-line intruder)
                                 (str (parent-line base) "\n" (parent-line (str/upper-case intruder))))
              upper (git-in! dir (str text "\n") "hash-object" "-t" commit-type-name "-w" "--literally" "--stdin")]
          (is (= [upper base intruder] (str/split (git! dir "rev-list" "--parents" "-1" upper) #" "))
              "git reads the uppercase hex line as a second parent")
          (is (some? (fix-head/unpushable-commits dir env base upper)) "so does unpushable-commits"))
        (forge-loose! dir commit commit-type-name
                      (text-bytes (str (str/replace (git! dir "cat-file" commit-type-name commit)
                                                    (parent-line intruder) (parent-line base))
                                       "\n")))
        (is (str/includes? (git! dir "cat-file" commit-type-name commit) (parent-line base)))
        (is (= [commit] (fix-head/unpushable-commits dir env base commit)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} a-sha256-repository-is-read-and-checked-test
  (testing "a fix commit in a SHA-256 repository: its files and base's texts are read, and it is one commit on base"
    (let [dir (repo! sha256-format {"README" "readme\n" "fix.txt" "base\n"})
          env (release/local-git-env)
          base (git! dir "rev-parse" "HEAD")
          commit (tree-commit! dir base {"README" (git! dir "rev-parse" "HEAD:README") "fix.txt" (blob! dir "fixed\n")})]
      (try
        (is (= "SHA-256" (git-object/id-algorithm base)))
        (is (= {:files [(modified "fix.txt" "fixed\n")] :base-texts {"fix.txt" "base\n"}}
               (dissoc (fix-head/commit-files dir env base commit) :objects)))
        (is (nil? (fix-head/unpushable-commits dir env base commit)))
        (testing "with base's blob of fix.txt rewritten: refused"
          (forge-loose! dir (git! dir "rev-parse" "HEAD:fix.txt") blob-type-name (text-bytes fake-credential))
          (is (nil? (fix-head/commit-files dir env base commit))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} a-planted-pack-entry-does-not-hide-a-credential-test
  (testing "a pack holds other bytes under base's blob id and the fix blob as a delta on them: git shows the fix blob without the credential, the remote rebuilds it with the credential, and commit-files refuses the commit"
    (let [dir (repo! sha1-format {"README" "readme\n" "settings.txt" real-base})
          remote (str (fs/create-temp-dir {:prefix "fix-objects-origin-"}))
          base (git! dir "rev-parse" "HEAD")
          branch-ref (str "refs/heads/" fixtures/branch)]
      (try
        (git! remote "init" "-q" "--bare")
        (git! dir "push" "-q" remote (str "HEAD:" branch-ref))
        (let [fix-id (plant-pack! dir (git! dir "rev-parse" "HEAD:settings.txt"))
              commit (tree-commit! dir base {"README" (git! dir "rev-parse" "HEAD:README") "settings.txt" fix-id})]
          (is (not (str/includes? (git! dir "cat-file" blob-type-name fix-id) token-value))
              "git shows the fix blob without the value")
          (git! dir "push" "-q" remote (str commit ":" branch-ref))
          (is (= (str/trim fake-credential) (git! remote "cat-file" blob-type-name fix-id))
              "a plain push gives the remote the credential")
          (is (nil? (fix-head/commit-files dir (release/local-git-env) base commit))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 0} a-forged-fix-tree-or-commit-is-not-read-test
  (let [env (release/local-git-env)]
    (testing "the fix commit's root tree rewritten to name a clean blob at fix.txt, where the tree's id names the credential: git shows the clean blob, and commit-files refuses the commit"
      (let [{:keys [dir base readme commit]} (fix-on-base! fake-credential)
            clean (blob! dir "fixed\n")]
        (try
          (forge-loose! dir (git! dir "rev-parse" (str commit "^{tree}")) git-object/tree-type-name
                        (tree-bytes [(file-entry "README" readme) (file-entry "fix.txt" clean)]))
          (is (= clean (git! dir "rev-parse" (str commit ":fix.txt"))))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "the fix commit rewritten to name a tree with a clean blob at fix.txt, where its id names the credential's tree: git shows the clean tree, and commit-files refuses the commit"
      (let [{:keys [dir base readme commit]} (fix-on-base! fake-credential)
            clean (tree-commit! dir base {"README" readme "fix.txt" (blob! dir "fixed\n")})
            text  (str (git! dir "cat-file" commit-type-name clean) "\n")]
        (try
          (forge-loose! dir commit commit-type-name (text-bytes text))
          (is (= text (str (git! dir "cat-file" commit-type-name commit) "\n")))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "the fix blob's object stored under a tree header with its bytes unchanged: they hash to its id as a blob, git reports a tree, and commit-files refuses the commit"
      (let [{:keys [dir base fix-blob commit]} (fix-on-base! "fixed\n")]
        (try
          (forge-loose! dir fix-blob git-object/tree-type-name (text-bytes "fixed\n"))
          (is (= git-object/tree-type-name (git! dir "cat-file" "-t" fix-blob)))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))))

(deftest ^{:stratum 0} an-added-file-s-base-forged-after-commit-files-test
  (testing "a file added in src/, then base's src tree rewritten after commit-files to hold it with the credential: the second gate run measures the file from the empty base texts commit-files read, so the fix is refused, and nothing is pushed"
    (let [{:keys [base worktree remote]} (pushed-repo! "fix-objects-")
          new-file (str (fs/path worktree "src" "new.txt"))]
      (try
        (fs/create-dirs (fs/path worktree "src"))
        (spit (str (fs/path worktree "src" "a.txt")) "a\n")
        (git! worktree "add" "src/a.txt")
        (git! worktree "commit" "-q" "-m" "src")
        (git! worktree "push" "-q" "origin" fixtures/branch)
        (let [head (git! worktree "rev-parse" "HEAD")
              a (git! worktree "rev-parse" "HEAD:src/a.txt")
              src-tree (git! worktree "rev-parse" "HEAD:src")
              forged #(tree-bytes [(file-entry "a.txt" a)
                                   (file-entry "new.txt" (blob! worktree (str "other\n" fake-credential)))])
              forge! #(forge-loose! worktree src-tree git-object/tree-type-name (forged))
              rewrite! #(spit new-file fake-credential)
              result (run-fix! worktree [(modified "src/new.txt" "harmless\n")] rewrite! forge!)]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" fixtures/branch))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} commit-files-lists-what-a-fix-changes-test
  (let [env (release/local-git-env)
        fix-of #(git! % "commit-tree" (git! % "write-tree") "-p" (git! % "rev-parse" "HEAD") "-m" "fix")]
    (testing "a fix that only deletes a file: no files, no base texts"
      (let [dir (repo! sha1-format {"README" "readme\n" "old.txt" "old\n"})
            base (git! dir "rev-parse" "HEAD")
            commit (tree-commit! dir base {"README" (git! dir "rev-parse" "HEAD:README")})]
        (try
          (is (= {:files [] :base-texts {}} (dissoc (fix-head/commit-files dir env base commit) :objects)))
          (finally (fs/delete-tree dir)))))
    (testing "a file changed in a directory: read, with base's text"
      (let [dir (repo! sha1-format {"README" "readme\n" "src/a.txt" "old\n"})
            base (git! dir "rev-parse" "HEAD")]
        (try
          (spit (str (fs/path dir "src" "a.txt")) "fixed\n")
          (git! dir "add" "-A")
          (is (= {:files [(modified "src/a.txt" "fixed\n")] :base-texts {"src/a.txt" "old\n"}}
                 (dissoc (fix-head/commit-files dir env base (fix-of dir)) :objects)))
          (finally (fs/delete-tree dir)))))
    (testing "the objects a push of the fix reads: both commits, then the root and src trees and src/a.txt's blobs, the fix's and base's of each"
      (let [dir (repo! sha1-format {"README" "readme\n" "src/a.txt" "old\n"})
            base (git! dir "rev-parse" "HEAD")]
        (try
          (spit (str (fs/path dir "src" "a.txt")) "fixed\n")
          (git! dir "add" "-A")
          (let [commit (fix-of dir)
                ids #(for [c [commit base]] (git! dir "rev-parse" (str c %)))]
            (is (= (concat [[commit-type-name commit] [commit-type-name base]]
                           (for [[path type] [["^{tree}" git-object/tree-type-name] [":src" git-object/tree-type-name]
                                              [":src/a.txt" blob-type-name]]
                                 id (ids path)]
                             [type id]))
                   (:objects (fix-head/commit-files dir env base commit)))))
          (finally (fs/delete-tree dir)))))
    (testing "a directory replaced by a file, and a file by a directory: each listed, with no base text"
      (let [dir (repo! sha1-format {"README" "readme\n" "d/x" "old\n" "f" "old\n"})
            base (git! dir "rev-parse" "HEAD")]
        (try
          (fs/delete-tree (fs/path dir "d"))
          (fs/delete-if-exists (fs/path dir "f"))
          (fs/create-dirs (fs/path dir "f"))
          (spit (str (fs/path dir "d")) "now a file\n")
          (spit (str (fs/path dir "f" "y")) "in a directory\n")
          (git! dir "add" "-A")
          (is (= {:files [(modified "d" "now a file\n") (modified "f/y" "in a directory\n")] :base-texts {}}
                 (dissoc (fix-head/commit-files dir env base (fix-of dir)) :objects)))
          (finally (fs/delete-tree dir)))))))

(deftest ^{:stratum 0} commit-files-reads-base-under-modes-git-no-longer-writes-test
  (let [env (release/local-git-env)]
    (testing "base entries under modes old git wrote, which git reads as 100644 and 40000: an entry the fix leaves alone is not listed, and base's text is read"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            legacy (blob! dir "legacy\n")
            a (blob! dir "a\n")
            inner (tree! dir (tree-bytes [(file-entry "b.txt" (blob! dir "old\n")) [legacy-file-mode "legacy.txt" legacy]]))
            base (git! dir "commit-tree" (tree! dir (tree-bytes [(file-entry "a" a) [legacy-tree-mode "dir" inner]])) "-m" "base")
            fixed-inner (tree! dir (tree-bytes [(file-entry "b.txt" (blob! dir "new\n")) (file-entry "legacy.txt" legacy)]))
            commit-of #(git! dir "commit-tree" (tree! dir (tree-bytes %)) "-p" base "-m" "fix")]
        (try
          (is (= {:files [(modified "dir/b.txt" "new\n")] :base-texts {"dir/b.txt" "old\n"}}
                 (dissoc (fix-head/commit-files dir env base
                                                (commit-of [(file-entry "a" a) [git-object/tree-mode "dir" fixed-inner]]))
                         :objects)))
          (is (= {:files [(modified "a" "changed\n")] :base-texts {"a" "a\n"}}
                 (dissoc (fix-head/commit-files dir env base
                                                (commit-of [(file-entry "a" (blob! dir "changed\n"))
                                                            [git-object/tree-mode "dir" inner]]))
                         :objects)))
          (finally (fs/delete-tree dir)))))
    (testing "a base entry whose mode has more digits than git reads, which git reads as 100644: an entry the fix leaves alone is not listed, and base's text is read"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            readme (git! dir "rev-parse" "HEAD:README")
            old (blob! dir "old\n")
            base (git! dir "commit-tree" (tree! dir (tree-bytes [(file-entry "README" readme)
                                                                  [overflowing-file-mode "long.txt" old]]))
                       "-m" "base")
            commit-of #(git! dir "commit-tree" (tree! dir (tree-bytes %)) "-p" base "-m" "fix")]
        (try
          (is (= git-object/regular-file-mode (first (str/split (git! dir "ls-tree" base "long.txt") #" ")))
              "git reads the mode as a regular file's")
          (is (= {:files [(modified "README" "new\n")] :base-texts {"README" "readme\n"}}
                 (dissoc (fix-head/commit-files dir env base (commit-of [(file-entry "README" (blob! dir "new\n"))
                                                                         (file-entry "long.txt" old)]))
                         :objects)))
          (is (= {:files [(modified "long.txt" "new\n")] :base-texts {"long.txt" "old\n"}}
                 (dissoc (fix-head/commit-files dir env base (commit-of [(file-entry "README" readme)
                                                                         (file-entry "long.txt" (blob! dir "new\n"))]))
                         :objects)))
          (finally (fs/delete-tree dir)))))))

(deftest ^{:stratum 0} commit-files-refuses-an-entry-it-does-not-take-test
  (let [env (release/local-git-env)]
    (testing "a changed entry whose name is not UTF-8, holds a '/', or is '..', '.' or empty: the commit is unreadable"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            readme (git! dir "rev-parse" "HEAD:README")
            fixed (blob! dir "fixed\n")
            base (git! dir "commit-tree" (tree! dir (tree-with-byte-name [(file-entry "README" readme)] base-name-byte fixed))
                       "-m" "base")
            commit-of #(git! dir "commit-tree" (tree! dir %) "-p" base "-m" "fix")]
        (try
          (is (nil? (fix-head/commit-files dir env base
                                           (commit-of (tree-with-byte-name [(file-entry "README" readme)]
                                                                           fix-name-byte fixed))))
              "named a and byte ff, holding the blob base holds at a and byte fe")
          (doseq [name ["x/y" ".." "." ""]]
            (is (nil? (fix-head/commit-files dir env base
                                             (commit-of (tree-bytes [(file-entry "README" readme)
                                                                     [git-object/regular-file-mode name fixed]]))))
                name))
          (finally (fs/delete-tree dir)))))
    (testing "a changed entry with a mode git does not write: the commit is unreadable"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            base (git! dir "rev-parse" "HEAD")
            tree (tree! dir (tree-bytes [(file-entry "README" (git! dir "rev-parse" "HEAD:README"))
                                         [legacy-file-mode "fix.txt" (blob! dir "fixed\n")]]))
            commit (git! dir "commit-tree" tree "-p" base "-m" "fix")]
        (try
          (is (= git-object/regular-file-mode (first (str/split (git! dir "ls-tree" commit "fix.txt") #" ")))
              "git reads the mode as a regular file's")
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "a changed directory entry that names a tag of a tree holding the credential: git reads through the tag, and the commit is unreadable"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            readme (git! dir "rev-parse" "HEAD:README")
            base (git! dir "rev-parse" "HEAD")
            inner (tree! dir (tree-bytes [(file-entry "x.txt" (blob! dir fake-credential))]))
            tag (tag! dir inner git-object/tree-type-name)
            commit (git! dir "commit-tree" (tree! dir (tree-bytes [(file-entry "README" readme) [git-object/tree-mode "d" tag]]))
                         "-p" base "-m" "fix")]
        (try
          (is (= "d/x.txt" (git! dir "diff-tree" "-r" "--name-only" base commit)) "git lists the tagged tree's file")
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "base's tree holding two entries named fix.txt, which git's fsck refuses: no one base entry to measure the fix from, so the commit is unreadable"
      (let [dir (repo! sha1-format {"README" "readme\n"})
            readme (git! dir "rev-parse" "HEAD:README")
            base (git! dir "commit-tree" (tree! dir (tree-bytes [(file-entry "README" readme)
                                                                 (file-entry "fix.txt" (blob! dir "old\n"))
                                                                 (file-entry "fix.txt" (blob! dir "other\n"))]))
                       "-m" "base")
            commit (tree-commit! dir base {"README" readme "fix.txt" (blob! dir "fixed\n")})]
        (try
          (is (str/includes? (:err (process/sh {:dir (str dir) :env env} "git" "fsck")) "duplicateEntries"))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))))

(deftest ^{:stratum 0} a-forged-base-object-does-not-hide-a-credential-test
  (let [env (release/local-git-env)
        fixed (str "base\n" fake-credential)
        setup #(fix-on-base! fixed)]
    (testing "base's blob of fix.txt rewritten to hold the credential: git shows it there, the gates reading base through git pass the fix, and commit-files refuses the commit"
      (let [{:keys [dir base commit]} (setup)]
        (try
          (forge-loose! dir (git! dir "rev-parse" "HEAD:fix.txt") blob-type-name (text-bytes fixed))
          (is (str/includes? (git! dir "cat-file" blob-type-name "HEAD:fix.txt") token-value))
          (is (dag/ok? (fix/check-fix dir base env {:code/files [(modified "fix.txt" fixed)]} nil nil)))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "base's root tree rewritten to name the fix blob at fix.txt: git shows no change to fix.txt, and commit-files refuses the commit"
      (let [{:keys [dir base readme fix-blob commit]} (setup)]
        (try
          (forge-loose! dir (git! dir "rev-parse" "HEAD^{tree}") git-object/tree-type-name
                        (tree-bytes [(file-entry "README" readme) (file-entry "fix.txt" fix-blob)]))
          (is (= "" (git! dir "diff-tree" "-r" "--name-only" base commit)))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))
    (testing "base's commit object rewritten to name a tree whose fix.txt holds the credential: git shows no change to fix.txt, and commit-files refuses the commit"
      (let [{:keys [dir base readme fix-blob commit]} (setup)
            tree (tree! dir (tree-bytes [(file-entry "README" readme) (file-entry "fix.txt" fix-blob)]))
            text (str/replace-first (str (git! dir "cat-file" commit-type-name base) "\n")
                                    #"^tree \S+" (str "tree " tree))]
        (try
          (forge-loose! dir base commit-type-name (text-bytes text))
          (is (= "" (git! dir "diff-tree" "-r" "--name-only" base commit)))
          (is (nil? (fix-head/commit-files dir env base commit)))
          (finally (fs/delete-tree dir)))))))
