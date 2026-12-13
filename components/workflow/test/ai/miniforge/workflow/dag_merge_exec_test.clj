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
(ns ai.miniforge.workflow.dag-merge-exec-test
  "enumerate-conflicts against a real conflicted merge."
  (:require
   [ai.miniforge.workflow.dag-merge-exec :as sut]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [run-git! commit-file!]]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private quoted-by-default-paths
  "Names git C-quotes unless asked for -z output. ASCII only, so the
   fixture does not depend on the JVM's file-name encoding."
  ["src/say \"hi\".txt" "src/back\\slash.txt"])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} conflicted-repo!
  "A repo mid-merge, with a content conflict on every path in
   `quoted-by-default-paths`. Returns the repo path; the caller deletes it."
  []
  (let [repo (str (fs/create-temp-dir {:prefix "merge-exec-test-"}))]
    (run-git! repo "init" "-b" "main")
    (run-git! repo "config" "user.email" "test@miniforge.ai")
    (run-git! repo "config" "user.name" "miniforge-test")
    (run-git! repo "config" "commit.gpgsign" "false")
    (doseq [path quoted-by-default-paths]
      (commit-file! repo path "base\n" "base"))
    (run-git! repo "checkout" "-b" "branch-a" "main")
    (doseq [path quoted-by-default-paths]
      (commit-file! repo path "from a\n" "a edit"))
    (run-git! repo "checkout" "-b" "branch-b" "main")
    (doseq [path quoted-by-default-paths]
      (commit-file! repo path "from b\n" "b edit"))
    (run-git! repo "checkout" "branch-a")
    ;; The merge exits non-zero on the conflict, so it bypasses run-git!.
    (shell/sh "git" "-C" repo "merge" "--no-edit" "--no-gpg-sign"
              "--no-verify" "branch-b")
    repo))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} enumerate-conflicts-keeps-paths-verbatim-test
  (testing "given conflicts on names git C-quotes by default → each path
            names its file in the worktree, with all three stages"
    (let [repo (conflicted-repo!)]
      (try
        (let [conflicts (sut/enumerate-conflicts repo)
              paths (map :path conflicts)]
          (is (= (set quoted-by-default-paths) (set paths)))
          (is (every? #(fs/exists? (fs/path repo %)) paths)
              "the resolution agent and the curator open these paths")
          (is (every? #(= ["1" "2" "3"] (:stages %)) conflicts)))
        (finally (fs/delete-tree repo))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-exec-test)

  :leave-this-here)
