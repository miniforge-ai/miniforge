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
(ns ai.miniforge.phase.file-context-test
  "load-files-in-scope reads only files whose real path is in the worktree:
   a symlink or `..` path that leaves it, and an absolute path, give nothing."
  (:require [ai.miniforge.phase.file-context :as sut]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "file-context-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} link! [link target]
  (Files/createSymbolicLink (.toPath (io/file link)) (.toPath (io/file target)) (make-array FileAttribute 0)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fixture
  "A worktree `root` beside `outside`, a directory holding secret.txt, with
   in.txt, a link to it, and links to the secret and to `outside`."
  []
  (let [parent  (temp-dir)
        root    (doto (io/file parent "root") .mkdirs)
        outside (doto (io/file parent "outside") .mkdirs)]
    (spit (io/file outside "secret.txt") "host secret\n")
    (spit (io/file root "in.txt") "in the tree\n")
    (link! (io/file root "link-in") (io/file root "in.txt"))
    (link! (io/file root "link-out") (io/file outside "secret.txt"))
    (link! (io/file root "dir-out") outside)
    {:root (str root) :secret (str (io/file outside "secret.txt"))}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reads-stay-in-the-worktree-test
  (let [{:keys [root secret]} (fixture)]
    (testing "a file in the tree, directly or through a link inside it → its content"
      (is (= "in the tree" (:content (sut/read-file-limited root "in.txt" 10))))
      (is (= "in the tree" (:content (sut/read-file-limited root "link-in" 10)))))
    (testing "a path whose real path leaves the tree → nil"
      (doseq [path ["link-out" "dir-out/secret.txt" "../outside/secret.txt" secret]]
        (is (nil? (sut/read-file-limited root path 10)) path)))
    (testing "load-files-in-scope keeps only the files in the tree"
      (is (= ["in.txt" "link-in"]
             (mapv :path (sut/load-files-in-scope root ["in.txt" "link-out" "dir-out/secret.txt"
                                                        "../outside/secret.txt" secret "link-in"])))))))
