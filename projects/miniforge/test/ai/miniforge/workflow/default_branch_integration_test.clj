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
(ns ai.miniforge.workflow.default-branch-integration-test
  "The branch a run starts from when it names none, read from real git
   repositories."
  (:require [ai.miniforge.workflow.default-branch :as default-branch]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git! [dir & args]
  (let [{:keys [exit err]} (apply shell/sh "git" "-C" (str dir)
                                  "-c" "user.name=Test" "-c" "user.email=test@example.com"
                                  "-c" "commit.gpgsign=false" args)]
    (when-not (zero? exit) (throw (ex-info err {:args args})))))

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "default-branch" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [dir]
  (doseq [f (reverse (file-seq dir))] (io/delete-file f true)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo-on!
  "A repository in DIR with one commit, on BRANCH."
  [dir branch]
  (.mkdirs (io/file dir))
  (git! dir "init" "-q" "-b" branch)
  (git! dir "commit" "-q" "--allow-empty" "-m" "init")
  dir)

(deftest ^{:stratum 1} a-directory-that-is-not-a-repository-has-no-default-test
  (let [root (temp-dir)]
    (try
      (is (nil? (default-branch/resolve-default (str root) :local)))
      (finally (delete-tree! root)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-clone-defaults-to-the-remote-s-default-branch-test
  (let [root (temp-dir)]
    (try
      (let [origin (repo-on! (io/file root "origin") "develop")
            clone  (io/file root "clone")]
        (git! root "clone" "-q" (str origin) (str clone))
        (git! clone "checkout" "-q" "-b" "feature")
        (testing "origin/HEAD's branch, not the one checked out"
          (is (= {:branch "develop" :source :origin-head} (default-branch/resolve-default (str clone) :local))))
        (testing "with no local branch of that name, a local run's default is the
                  remote-tracking ref, from which a worktree can be cut; a
                  governed run's is still the remote's name"
          (git! clone "branch" "-q" "-D" "develop")
          (is (= {:branch "origin/develop" :source :origin-head}
                 (default-branch/resolve-default (str clone) :local)))
          (git! clone "worktree" "add" "-q" "-b" "task" (str (io/file root "wt")) "origin/develop")
          (is (= "task\n" (:out (shell/sh "git" "-C" (str (io/file root "wt")) "branch" "--show-current")))
              "the worktree is on its task branch")
          (is (= {:branch "develop" :source :origin-head}
                 (default-branch/resolve-default (str clone) :governed)))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} a-repository-without-origin-head-defaults-to-its-branch-test
  (let [root (temp-dir)]
    (try
      (let [repo (repo-on! (io/file root "repo") "trunk")]
        (is (= {:branch "trunk" :source :current-branch} (default-branch/resolve-default (str repo) :local)))
        (testing "a detached checkout's default is its commit, HEAD"
          (git! repo "checkout" "-q" "--detach")
          (is (= {:branch "HEAD" :source :current-branch} (default-branch/resolve-default (str repo) :local)))))
      (finally (delete-tree! root)))))
