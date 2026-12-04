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
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.repo-index.interface :as repo-index]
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

(defn- ^{:stratum 0} git-env
  "This process's environment without GIT_* variables, so a git run from a
   test cannot be pointed at another repository by a hook's environment."
  []
  (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv)))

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

(defn- ^{:stratum 1} git!
  "Run git in `dir`; return its trimmed stdout, or fail the test."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" (concat args [:dir (str dir) :env (git-env)]))]
    (is (zero? exit) (str "git " (str/join " " args) ": " err))
    (str/trim out)))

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

(deftest ^{:stratum 2} matches-git-for-a-real-linked-worktree-test
  (testing "the resolved directory is git's own --git-common-dir"
    (let [main (temp-dir)
          worktree (io/file (temp-dir) "wt")]
      (git! main "init" "-q")
      (git! main "-c" "user.name=t" "-c" "user.email=t@example.invalid"
            "commit" "-q" "--allow-empty" "-m" "init")
      (git! main "worktree" "add" "-q" (str worktree))
      (is (= (.getCanonicalFile (io/file (git! worktree "rev-parse" "--path-format=absolute"
                                               "--git-common-dir")))
             (.getCanonicalFile (storage/git-common-dir worktree)))))))

(deftest ^{:stratum 2} the-cache-keeps-only-the-newest-indexes-test
  (testing "a save deletes the oldest cache files beyond the bound"
    (let [root (temp-repo-root)
          bound @#'storage/max-cached-indexes
          extra 2
          shas (map #(str "tree" %) (range (+ bound extra)))]
      (doseq [[i sha] (map-indexed vector shas)]
        (storage/save-index root {:tree-sha sha})
        ;; Distinct, increasing write times, independent of clock resolution.
        (.setLastModified (io/file (cache-dir (io/file root ".git")) (str sha ".edn"))
                          (* 1000 (inc i))))
      (storage/save-index root {:tree-sha "newest"})
      (let [kept (set (map #(.getName ^java.io.File %)
                           (.listFiles (cache-dir (io/file root ".git")))))]
        (is (= bound (count kept)))
        (is (contains? kept "newest.edn"))
        (is (not-any? #(contains? kept (str % ".edn")) (take (inc extra) shas))
            "the oldest files are the ones deleted")))))

(deftest ^{:stratum 2} a-cache-hit-reads-files-from-the-requesting-worktree-test
  (testing "two worktrees at one tree share a cache entry; each index names its own checkout"
    (let [main (temp-dir)
          worktree (io/file (temp-dir) "wt")]
      (spit (io/file main "a.txt") "hello\n")
      (git! main "init" "-q")
      (git! main "add" "a.txt")
      (git! main "-c" "user.name=t" "-c" "user.email=t@example.invalid"
            "commit" "-q" "-m" "init")
      (git! main "worktree" "add" "-q" (str worktree))
      (let [first-index (repo-index/build-index (str main))
            second-index (repo-index/build-index (str worktree))]
        (is (= (:tree-sha first-index) (:tree-sha second-index)) "the same tree, so a cache hit")
        (is (= (str worktree) (:repo-root second-index)))
        (is (= (str main) (:repo-root first-index)))))))

(deftest ^{:stratum 2} save-index-failure-leaves-no-temp-file-test
  (testing "a failed move returns nil and removes its temp file"
    ;; A non-empty directory where the index file belongs makes the
    ;; replacing move fail deterministically.
    (let [root (temp-repo-root)
          blocker (io/file (cache-dir (io/file root ".git")) "abc123.edn")]
      (.mkdirs blocker)
      (spit (io/file blocker "keep") "x")
      (is (nil? (storage/save-index root {:tree-sha "abc123"})))
      (is (empty? (temp-files root)) "no orphaned temp file after the failed move"))))

(deftest ^{:stratum 2} save-index-preserves-existing-on-write-failure-test
  (testing "a write failure during second save leaves the first index intact"
    ;; with-redefs intercepts spit so it writes corrupt bytes then throws,
    ;; mimicking an out-of-disk-space scenario mid-write.
    ;; With the atomic impl, spit targets the temp file — destination is
    ;; untouched — so the first index is still readable after the failure.
    (let [root       (temp-repo-root)
          first-idx  {:tree-sha "abc" :files [{:path "src/first.clj"}]}
          second-idx {:tree-sha "abc" :files [{:path "src/second.clj"}]}
          orig-spit  clojure.core/spit]
      (is (some? (storage/save-index root first-idx)))
      (with-redefs [clojure.core/spit
                    (fn [f _content]
                      (orig-spit f "{:partial true" :append false)
                      (throw (java.io.IOException. "simulated disk-full")))]
        (is (nil? (storage/save-index root second-idx))))
      (is (= first-idx (storage/load-index root "abc"))
          "first index survives the failed second write")
      (is (empty? (temp-files root)) "no orphaned temp file after the failure"))))
