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
(ns ai.miniforge.repo-index.storage-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.repo-index.storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir
  []
  (.toFile (java.nio.file.Files/createTempDirectory
            "repo-index-storage-test" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn- ^{:stratum 0} cache-dir
  "Where the index cache of a repository with `common-dir` lives."
  [common-dir]
  (io/file common-dir "miniforge" "index"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} temp-repo-root
  "A directory with a `.git` directory, as `git init` leaves it."
  []
  (doto (temp-dir) (-> (io/file ".git") .mkdirs)))

(defn- ^{:stratum 1} temp-files
  "Names of leftover temp files in the repo's index cache."
  [repo-root]
  (->> (.listFiles (cache-dir (io/file repo-root ".git")))
       (map #(.getName ^java.io.File %))
       (filter #(str/ends-with? % ".tmp"))))

(deftest ^{:stratum 1} a-relative-gitdir-without-commondir-is-the-git-dir-test
  (testing "a submodule's .git file: gitdir relative to the root, no commondir"
    (let [root (temp-dir)
          modules (io/file root ".." (str (.getName root) "-modules") "sub")]
      (.mkdirs modules)
      (spit (io/file root ".git") (str "gitdir: ../" (.getName root) "-modules/sub\n"))
      (is (= (.getCanonicalFile modules) (storage/git-common-dir root))))))

(deftest ^{:stratum 1} outside-a-git-repository-nothing-is-cached-test
  (testing "no .git entry: no cache path, save and load return nil"
    (let [root (temp-dir)]
      (is (nil? (storage/git-common-dir root)))
      (is (nil? (storage/save-index root {:tree-sha "abc123"})))
      (is (nil? (storage/load-index root "abc123")))
      (is (empty? (.listFiles root)) "nothing was written"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} save-index-round-trips-and-leaves-no-temp-file-test
  (testing "a saved index loads back unchanged and its temp file is gone"
    (let [root (temp-repo-root)
          index {:tree-sha "abc123" :files [{:path "src/a.clj"}]}]
      (is (some? (storage/save-index root index)))
      (is (= index (storage/load-index root "abc123")))
      (is (empty? (temp-files root))))))

(deftest ^{:stratum 2} the-cache-stays-out-of-the-working-tree-test
  (testing "the index is written under .git, so it is never an untracked file"
    (let [root (temp-repo-root)
          path (storage/save-index root {:tree-sha "abc123"})]
      (is (= (str (io/file (cache-dir (io/file root ".git")) "abc123.edn")) path))
      (is (not (.exists (io/file root ".miniforge"))))
      (is (= [".git"] (map #(.getName ^java.io.File %) (.listFiles root)))))))

(deftest ^{:stratum 2} a-linked-worktree-uses-the-common-git-dir-test
  (testing "a .git file naming a gitdir with a relative commondir"
    (let [main (temp-repo-root)
          gitdir (io/file main ".git" "worktrees" "task")
          worktree (temp-dir)]
      (.mkdirs gitdir)
      (spit (io/file gitdir "commondir") "../..\n")
      (spit (io/file worktree ".git") (str "gitdir: " gitdir "\n"))
      (is (= (.getCanonicalFile (io/file main ".git")) (storage/git-common-dir worktree)))
      (testing "and shares the main checkout's cache"
        (storage/save-index main {:tree-sha "shared"})
        (is (= {:tree-sha "shared"} (storage/load-index worktree "shared")))))))
