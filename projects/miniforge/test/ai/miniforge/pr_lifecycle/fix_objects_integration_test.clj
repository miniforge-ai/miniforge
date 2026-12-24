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
   id. Other bytes stored under an id as a loose object make the commit
   unreadable, where git itself shows them. Real git repositories, SHA-1
   and SHA-256."
  (:require
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git! pushed-repo! sha1-format sha256-format]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.git-object :as git-object :refer [blob-type-name commit-type-name]]
   [ai.miniforge.pr-lifecycle.fix-objects-fixtures
    :refer [blob! fake-credential file-entry fix-on-base! forge-loose! git-in! modified parent-line repo! run-fix!
            text-bytes token-value tree-bytes tree-commit!]]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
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
               (fix-head/commit-files dir env base commit)))
        (is (nil? (fix-head/unpushable-commits dir env base commit)))
        (testing "with base's blob of fix.txt rewritten: refused"
          (forge-loose! dir (git! dir "rev-parse" "HEAD:fix.txt") blob-type-name (text-bytes fake-credential))
          (is (nil? (fix-head/commit-files dir env base commit))))
        (finally (fs/delete-tree dir))))))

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
