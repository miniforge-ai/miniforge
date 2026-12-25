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
(ns ai.miniforge.gate.git-change-test
  "The shared git helpers read a zero-context diff into added lines and
   base text, and measure from the task base, never HEAD."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [capsule-ctx fifo-link! head-of temp-git-repo
                                                    without-blocking]]
            [babashka.fs :as fs]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private diff-text
  "A zero-context diff with an addition, a deletion, and a change."
  "--- a/f\n+++ b/f\n@@ -2,0 +3,2 @@\n+x\n++y\n@@ -5 +8,0 @@\n-gone\n@@ -7 +9 @@\n-old\n+z\n")

(deftest ^{:stratum 0} every-call-refuses-hooks-and-ext-test
  (let [argv (vec (git-change/git-argv "status"))
        i (.indexOf ^java.util.List argv "status")]
    (is (= ["core.hooksPath=/dev/null" "core.fsmonitor=false" "protocol.ext.allow=never"]
           (filterv #{"core.hooksPath=/dev/null" "core.fsmonitor=false" "protocol.ext.allow=never"}
                    (subvec argv 0 i))))))

(deftest ^{:stratum 0} scratch-dir-is-owner-only-test
  (let [dir (git-change/scratch-dir "mf-git-change-test-")]
    (try
      (is (= "rwx------" (fs/posix->str (fs/posix-file-permissions dir))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} base-candidates-never-fall-back-to-head-test
  (is (= ["refs/a" "refs/b" "abc123"]
         (git-change/base-candidates {:code/base-refs ["refs/a"]}
                                     {:execution/task-base-refs ["refs/b"]
                                      :execution/environment-metadata {:base-sha "abc123"}})))
  (is (empty? (git-change/base-candidates {} {}))))

(deftest ^{:stratum 0} version-diff-of-a-new-path-adds-every-line-test
  (let [dir (git-change/scratch-dir "mf-git-change-test-")]
    (try
      (is (= [[1 "a"] [2 "b"]]
             (git-change/added-lines (git-change/version-diff {} nil "new.clj" "a\nb\n" dir "0"))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} base-text-without-a-base-is-nil-test
  (is (nil? (git-change/base-text {} nil "src/a.clj"))))

(deftest ^{:stratum 0} changed-paths-lists-what-the-checkout-still-holds-test
  (let [names ["committed.clj" "edited.clj" "moved.clj" "deleted.clj" "same.clj"]
        dir   (temp-git-repo (zipmap names (repeat "(ns demo)\n")))
        base  (head-of dir)
        git   #(apply shell/sh "git" "-C" dir %&)]
    (spit (str dir "/committed.clj") "(ns demo)\n(def x 1)\n")
    (git "commit" "-qam" "after the base")
    (spit (str dir "/edited.clj") "(ns demo)\n(def y 2)\n")
    (git "mv" "moved.clj" "renamed.clj")
    (fs/delete (str dir "/deleted.clj"))
    (spit (str dir "/.gitignore") "ignored.clj\n")
    (spit (str dir "/ignored.clj") "(ns ignored)\n")
    (spit (str dir "/new file.clj") "(ns new)\n")
    (is (= ["committed.clj" "edited.clj" "renamed.clj" ".gitignore" "new file.clj"]
           (git-change/changed-paths {:execution/worktree-path dir} base))
        "committed and uncommitted edits, a rename's new path and untracked files; no deleted or ignored path")
    (is (nil? (git-change/changed-paths {:execution/worktree-path dir} "no-such-ref")))))

(deftest ^{:stratum 0} checkout-is-an-executor-or-a-worktree-test
  (let [governed {:execution/execute-fn      (constantly nil)
                  :execution/capsule-workdir "/workspace"
                  :execution/worktree-path   "/host/worktree"}]
    (is (true? (git-change/checkout? governed)))
    (is (true? (git-change/checkout? {:execution/worktree-path "/host/worktree"})))
    (is (false? (git-change/checkout? {})))
    (is (= "/workspace" (git-change/checkout-path governed)) "a governed run's path is its capsule's")
    (is (= "/host/worktree" (git-change/checkout-path {:execution/worktree-path "/host/worktree"})))))

(deftest ^{:stratum 0} file-text-reads-only-regular-files-test
  (let [dir  (temp-git-repo {"a file.clj" "(ns a)\n"})
        fifo (fifo-link! dir "pipe.clj")]
    (fs/create-sym-link (fs/path dir "link.clj") (fs/path dir "a file.clj"))
    (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
      (is (= "(ns a)\n" (git-change/file-text ctx "a file.clj")))
      (is (= "(ns a)\n" (git-change/file-text ctx "link.clj")) "a link to a regular file is read through")
      (is (nil? (without-blocking fifo #(git-change/file-text ctx "pipe.clj"))) "a link to a FIFO is not opened")
      (is (nil? (git-change/file-text ctx "missing.clj"))))))

(deftest ^{:stratum 0} base-or-head-prefers-a-resolvable-base-test
  (let [dir  (temp-git-repo {"a.clj" "(ns a)\n"})
        base (head-of dir)
        ctx  {:execution/worktree-path dir}]
    (spit (str dir "/a.clj") "(ns a)\n(def x 1)\n")
    (shell/sh "git" "-C" dir "commit" "-qam" "after the base")
    (is (= base (git-change/base-or-head {:code/base-refs ["no-such-ref" base]} ctx))
        "the first candidate that resolves, not HEAD")
    (is (= (head-of dir) (git-change/base-or-head {:code/base-refs ["no-such-ref"]} ctx))
        "HEAD when no candidate resolves")
    (is (nil? (git-change/base-or-head {} {:execution/worktree-path (str (fs/create-temp-dir))}))
        "nil outside a repository")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} added-lines-follows-hunk-headers-test
  (is (= [[3 "x"] [4 "+y"] [9 "z"]] (git-change/added-lines diff-text))))

(deftest ^{:stratum 1} touched-lines-covers-additions-and-the-sides-of-removals-test
  (is (= #{3 4 8 9} (git-change/touched-lines diff-text))
      "lines 3-4 added; line 8 the removal's line before, 9 after it and changed")
  (is (= #{5} (git-change/touched-lines "@@ -5 +5 @@\n-old\n+new\n"))
      "a replaced line touches neither line beside it")
  (is (= #{5 6} (git-change/touched-lines "@@ -5 +5,2 @@\n-old\n+new\n+more\n"))
      "nor does one replaced by two")
  (is (= #{4 5 6} (git-change/touched-lines "@@ -5,2 +5 @@\n-old\n-gone\n+new\n"))
      "two lines replaced by one leave one removed, so the lines beside them are touched")
  (is (= #{1} (git-change/touched-lines "@@ -1,2 +0,0 @@\n-a\n-b\n"))
      "a removal at the top touches the new first line")
  (is (= #{} (git-change/touched-lines "")) "no hunks"))
