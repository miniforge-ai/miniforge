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
(ns ai.miniforge.pr-lifecycle.responder-fix-read-test
  "gather-context reads a comment's file only inside the PR's worktree: a
   symlink the PR adds, a `..` path and an absolute path give no content."
  (:require [ai.miniforge.pr-lifecycle.responder-fix :as sut]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "responder-fix-read-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} git-env
  "This process's environment without GIT_* variables."
  []
  (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fixture
  "A git worktree `root` beside `outside`, which holds secret.txt; `root`
   holds a.clj and a link to the secret, as a fork's PR could add."
  []
  (let [parent  (temp-dir)
        root    (doto (io/file parent "root") .mkdirs)
        outside (doto (io/file parent "outside") .mkdirs)
        secret  (io/file outside "secret.txt")]
    (spit secret "host secret\n")
    (spit (io/file root "a.clj") "(ns a)\n")
    (Files/createSymbolicLink (.toPath (io/file root "link.clj")) (.toPath secret) (make-array FileAttribute 0))
    (is (zero? (:exit (shell/sh "git" "init" "-q" :dir (str root) :env (git-env)))))
    {:root (str root) :secret (str secret)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} gather-context-reads-only-files-in-the-worktree-test
  (let [{:keys [root secret]} (fixture)
        groups (mapv (fn [p] {:path p}) ["a.clj" "link.clj" "../outside/secret.txt" secret])]
    (with-redefs [sut/fetch-pr-diff (constantly "diff")]
      (let [{:keys [diff files]} (sut/gather-context root 1 groups)]
        (testing "the file in the tree is read"
          (is (= [{:path "a.clj" :content "(ns a)\n"}] files)))
        (testing "no path that leaves the tree is read"
          (is (not-any? #(str/includes? (:content %) "host secret") files)))
        (is (= "diff" diff))))))
