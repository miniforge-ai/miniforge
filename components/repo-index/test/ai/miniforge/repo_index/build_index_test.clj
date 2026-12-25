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

(defn- ^{:stratum 0} line-count
  "The line count `index` records for `path`."
  [index path]
  (some #(when (= path (:path %)) (:lines %)) (:files index)))

;; A link at `link` to `target`.
(defn- ^{:stratum 0} link!
  [link target]
  (java.nio.file.Files/createSymbolicLink (.toPath (io/file link)) (.toPath (io/file target))
                                          (make-array java.nio.file.attribute.FileAttribute 0)))

(defn- ^{:stratum 0} no-secret?
  "True when no file in `index` or its search index holds \"hostsecret\"."
  [index]
  (and (empty? (repo-index/search-lex (repo-index/build-search-index index) "hostsecret"))
       (not-any? #(some-> (repo-index/get-file index (:path %)) :content (str/includes? "hostsecret"))
                 (:files index))))

(defn- ^{:stratum 0} git!
  "Run git in `dir`; fail the test when it fails. GIT_* variables are
   dropped from its environment, so a hook's environment cannot point it at
   another repository."
  [dir & args]
  (let [env (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))
        {:keys [exit err]} (apply shell/sh "git" (concat args [:dir (str dir) :env env]))]
    (is (zero? exit) (str "git " (str/join " " args) ": " err))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} commit-all!
  "Init a repo in `dir` and commit everything in it, unsigned."
  [dir]
  (git! dir "init" "-q")
  (git! dir "add" "-A")
  (git! dir "-c" "user.name=t" "-c" "user.email=t@example.invalid" "-c" "commit.gpgsign=false"
        "commit" "-q" "-m" "init"))

(deftest ^{:stratum 1} each-worktree-gets-its-own-counts-test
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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-committed-symlink-is-not-indexed-test
  (testing "a link the tree commits, to a file outside it, is left out of the index and the search index"
    (let [parent  (temp-dir)
          repo    (doto (io/file parent "repo") .mkdirs)
          secret  (io/file parent "secret.txt")]
      (spit secret "hostsecret\n")
      (spit (io/file repo "a.txt") "one\n")
      (link! (io/file repo "link.txt") secret)
      (commit-all! repo)
      (let [index (repo-index/build-index (str repo))]
        (is (= ["a.txt"] (mapv :path (:files index))))
        (is (= [{:path "link.txt" :reason :symlink}] (:files-skipped index)))
        (is (nil? (repo-index/get-file index "link.txt")))
        (is (no-secret? index)))))
  (testing "a link named as another entry's C-quoted name is not read through that entry"
    (let [parent (temp-dir)
          repo   (doto (io/file parent "repo") .mkdirs)
          secret (io/file parent "secret.txt")]
      (spit secret "hostsecret\n")
      (spit (io/file repo "a\"b") "plain\n")
      (link! (io/file repo "\"a\\\"b\"") secret)
      (commit-all! repo)
      (let [index (repo-index/build-index (str repo))]
        (is (= ["a\"b"] (mapv :path (:files index))) "the entry keeps its own name")
        (is (no-secret? index)))))
  (testing "the last entry's trailing space is kept, so `x ` is not read as the link `x`"
    (let [parent (temp-dir)
          repo   (doto (io/file parent "repo") .mkdirs)
          secret (io/file parent "secret.txt")]
      (spit secret "hostsecret\n")
      (spit (io/file repo "a.txt") "one\n")
      (spit (io/file repo "x ") "plain\n")
      (link! (io/file repo "x") secret)
      (commit-all! repo)
      (let [index (repo-index/build-index (str repo))]
        (is (= ["a.txt" "x "] (mapv :path (:files index))))
        (is (= [{:path "x" :reason :symlink}] (:files-skipped index)))
        (is (no-secret? index)))))
  (testing "an entry's leading space is kept, so ` link.txt` is not read as the link `link.txt`"
    (let [parent (temp-dir)
          repo   (doto (io/file parent "repo") .mkdirs)
          secret (io/file parent "secret.txt")]
      (spit secret "hostsecret\n")
      (spit (io/file repo "a.txt") "one\n")
      (spit (io/file repo " link.txt") "plain\n")
      (link! (io/file repo "link.txt") secret)
      (commit-all! repo)
      (let [index (repo-index/build-index (str repo))]
        (is (= [" link.txt" "a.txt"] (mapv :path (:files index))))
        (is (= [{:path "link.txt" :reason :symlink}] (:files-skipped index)))
        (is (no-secret? index)))))
  (testing "a committed directory that a link replaced on disk is left out"
    (let [parent  (temp-dir)
          repo    (doto (io/file parent "repo") .mkdirs)
          outside (doto (io/file parent "outside") .mkdirs)]
      (spit (io/file outside "f.txt") "hostsecret\n")
      (.mkdirs (io/file repo "d"))
      (spit (io/file repo "d" "f.txt") "decoy\n")
      (spit (io/file repo "a.txt") "one\n")
      (commit-all! repo)
      (io/delete-file (io/file repo "d" "f.txt"))
      (io/delete-file (io/file repo "d"))
      (link! (io/file repo "d") outside)
      (let [index (repo-index/build-index (str repo))]
        (is (= ["a.txt"] (mapv :path (:files index))))
        (is (= [{:path "d/f.txt" :reason :symlink}] (:files-skipped index)))
        (is (nil? (repo-index/get-file index "d/f.txt")))
        (is (no-secret? index))))))
