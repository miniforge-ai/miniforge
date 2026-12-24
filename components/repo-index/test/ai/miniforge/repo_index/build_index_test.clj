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
(ns ai.miniforge.repo-index.build-index-test
  "build-index scans the checkout it is given: two worktrees at one HEAD
   with different working-tree contents each get their own counts, and
   nothing is written under the repository."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.repo-index.interface :as repo-index]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir
  []
  (.toFile (java.nio.file.Files/createTempDirectory
            "build-index-test" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn- ^{:stratum 0} git-env
  "This process's environment without GIT_* variables, so a git run from a
   test cannot be pointed at another repository by a hook's environment."
  []
  (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv)))

(defn- ^{:stratum 0} line-count
  "The line count `index` records for `path`."
  [index path]
  (some #(when (= path (:path %)) (:lines %)) (:files index)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} git!
  "Run git in `dir`; fail the test when it fails."
  [dir & args]
  (let [{:keys [exit err]} (apply shell/sh "git" (concat args [:dir (str dir) :env (git-env)]))]
    (is (zero? exit) (str "git " (str/join " " args) ": " err))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-worktree-gets-its-own-counts-test
  (testing "an edit in one worktree does not change the other's index of the same HEAD"
    (let [main (temp-dir)
          worktree (io/file (temp-dir) "wt")]
      (spit (io/file main "a.txt") "one\n")
      (git! main "init" "-q")
      (git! main "add" "a.txt")
      (git! main "-c" "user.name=t" "-c" "user.email=t@example.invalid" "-c" "commit.gpgsign=false"
            "commit" "-q" "-m" "init")
      (git! main "worktree" "add" "-q" (str worktree))
      (spit (io/file worktree "a.txt") "one\ntwo\nthree\n")
      (let [edited (repo-index/build-index (str worktree))
            clean (repo-index/build-index (str main))]
        (is (= (:tree-sha edited) (:tree-sha clean)) "one HEAD tree")
        (is (= 3 (line-count edited "a.txt")))
        (is (= 1 (line-count clean "a.txt")))
        (is (= (str main) (:repo-root clean))))
      (testing "and nothing is cached under the repository"
        (is (not (.exists (io/file main ".git" "miniforge"))))
        (is (not (.exists (io/file main ".miniforge"))))))))

(deftest ^{:stratum 2} a-committed-symlink-is-not-indexed-test
  (testing "a link the tree commits, to a file outside it, is left out of the index and the search index"
    (let [parent  (temp-dir)
          repo    (doto (io/file parent "repo") .mkdirs)
          secret  (io/file parent "secret.txt")]
      (spit secret "hostsecret\n")
      (spit (io/file repo "a.txt") "one\n")
      (java.nio.file.Files/createSymbolicLink (.toPath (io/file repo "link.txt")) (.toPath secret)
                                              (make-array java.nio.file.attribute.FileAttribute 0))
      (git! repo "init" "-q")
      (git! repo "add" "a.txt" "link.txt")
      (git! repo "-c" "user.name=t" "-c" "user.email=t@example.invalid" "-c" "commit.gpgsign=false"
            "commit" "-q" "-m" "init")
      (let [index (repo-index/build-index (str repo))]
        (is (= ["a.txt"] (mapv :path (:files index))))
        (is (nil? (repo-index/get-file index "link.txt")))
        (is (empty? (repo-index/search-lex (repo-index/build-search-index index) "hostsecret"))))))
  (testing "a committed link to a FIFO outside the tree does not stall the scan, which never opens it"
    (let [parent (temp-dir)
          repo   (doto (io/file parent "repo") .mkdirs)
          fifo   (io/file parent "fifo")]
      (is (zero? (:exit (shell/sh "mkfifo" (str fifo)))))
      (spit (io/file repo "a.txt") "one\n")
      (java.nio.file.Files/createSymbolicLink (.toPath (io/file repo "fifo-link")) (.toPath fifo)
                                              (make-array java.nio.file.attribute.FileAttribute 0))
      (git! repo "init" "-q")
      (git! repo "add" "a.txt" "fifo-link")
      (git! repo "-c" "user.name=t" "-c" "user.email=t@example.invalid" "-c" "commit.gpgsign=false"
            "commit" "-q" "-m" "init")
      (let [index (deref (future (repo-index/build-index (str repo))) 30000 ::timed-out)]
        (is (not= ::timed-out index) "the scan returned")
        (is (= ["a.txt"] (mapv :path (:files index))))))))
