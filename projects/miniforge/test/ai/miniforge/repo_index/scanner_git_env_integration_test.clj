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
(ns ai.miniforge.repo-index.scanner-git-env-integration-test
  "The scanner's git reads the repository it is given, and the trees its
   commit ids name. An inherited variable that binds git to another
   repository, a refs/replace ref, and a ref under the namespace an
   inherited GIT_REPLACE_REF_BASE names change nothing it lists, and
   it lists the tree whose id it records. Real git
   in temp repositories, so it sits with the project's tests."
  (:require
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.repo-index.interface :as repo-index]
   [ai.miniforge.repo-index.scanner-git :as scanner-git]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "git with ARGS in DIR, hooks off and unsigned, from this process's
   environment without `git-env/repository-env-vars`, so a hook that runs
   the test cannot point it at another repository. Its trimmed output;
   throws when git fails."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null"
                                      "-c" "user.name=t" "-c" "user.email=t@example.invalid"
                                      "-c" "commit.gpgsign=false" "-c" "init.defaultBranch=main"
                                      (concat args [:dir (str dir)
                                                    :env (git-env/without-repository-env (System/getenv))]))]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} paths
  "The paths INDEX lists."
  [index]
  (mapv :path (:files index)))

(defn- ^{:stratum 0} scan-with
  "The index of REPO built while the scanner's git starts from this
   process's environment plus VARS."
  [repo vars]
  (with-redefs [scanner-git/process-env (constantly (merge (into {} (System/getenv)) vars))]
    (repo-index/build-index repo)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-repos
  "Call F with {:repo :other :head :replacement}. Both repositories are
   made with no template. :repo is checked out at :head, which holds
   a.txt; :replacement is a commit there whose tree holds b.txt instead;
   :other is another repository, holding other.txt. Both are deleted
   after."
  [f]
  (let [base (fs/create-temp-dir {:prefix "scanner-git-env-"})]
    (try
      (let [repo  (str (fs/path base "repo"))
            other (str (fs/path base "other"))]
        (doseq [[dir file] [[repo "a.txt"] [other "other.txt"]]]
          (fs/create-dirs dir)
          (git! dir "init" "-q" "--template=")
          (spit (str (fs/path dir file)) "text\n")
          (git! dir "add" file)
          (git! dir "commit" "-q" "-m" file))
        (git! repo "checkout" "-q" "-b" "side")
        (git! repo "rm" "-q" "a.txt")
        (spit (str (fs/path repo "b.txt")) "text\n")
        (git! repo "add" "b.txt")
        (git! repo "commit" "-q" "-m" "b.txt")
        (let [replacement (git! repo "rev-parse" "HEAD")]
          (git! repo "checkout" "-q" "main")
          (f {:repo repo :other other :head (git! repo "rev-parse" "HEAD") :replacement replacement})))
      (finally
        (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-inherited-repository-variable-does-not-move-the-scan
  (with-repos
    (fn [{:keys [repo other]}]
      (let [other-git (str (fs/path other ".git"))
            tree      (git! repo "rev-parse" "HEAD^{tree}")]
        (doseq [[k v] {"GIT_DIR"              other-git
                       "GIT_COMMON_DIR"       other-git
                       "GIT_OBJECT_DIRECTORY" (str (fs/path other-git "objects"))}]
          (testing (str "given an inherited " k " naming another repository → the given
                    repository's files and tree")
            (let [index (scan-with repo {k v})]
              (is (= ["a.txt"] (paths index)) k)
              (is (= tree (:tree-sha index)) k))))))))

(deftest ^{:stratum 2} test-a-replacement-ref-does-not-change-the-tree-read
  (with-repos
    (fn [{:keys [repo head replacement]}]
      (testing "given a refs/replace ref for the checked-out commit, which git without
                --no-replace-objects reads → the commit's own files"
        (git! repo "replace" head replacement)
        (is (= "b.txt" (git! repo "ls-tree" "--name-only" "HEAD")))
        (is (= ["a.txt"] (paths (scan-with repo {})))))
      (testing "given that ref under refs/other/ and an inherited GIT_REPLACE_REF_BASE
                naming it → the commit's own files"
        (git! repo "replace" "-d" head)
        (git! repo "update-ref" (str "refs/other/" head) replacement)
        (is (= ["a.txt"] (paths (scan-with repo {"GIT_REPLACE_REF_BASE" "refs/other/"}))))))))

(deftest ^{:stratum 2} test-the-files-listed-are-the-tree-recorded
  (with-repos
    (fn [{:keys [repo]}]
      (testing "given HEAD moved to another commit after the scan reads its tree id
                → the files of the tree whose id the index records"
        (let [tree      (git! repo "rev-parse" "HEAD^{tree}")
              read-tree scanner-git/tree-sha
              index     (with-redefs [scanner-git/tree-sha
                                      (fn [root]
                                        (let [t (read-tree root)]
                                          (git! repo "checkout" "-q" "side")
                                          t))]
                          (repo-index/build-index repo))]
          (is (= "b.txt" (git! repo "ls-tree" "--name-only" "HEAD")))
          (is (= tree (:tree-sha index)))
          (is (= ["a.txt"] (paths index))))))))
