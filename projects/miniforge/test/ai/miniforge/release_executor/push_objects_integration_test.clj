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
(ns ai.miniforge.release-executor.push-objects-integration-test
  "push-commit! sends the commit's own parents and root tree: a second
   parent that a replace ref, a graft, the commit-graph file or a pack
   bitmap gives the commit is neither read nor pushed, and neither is a
   root tree the commit-graph file gives it. Project tests: each builds
   real repositories and pushes, which takes longer than a brick test may."
  (:require
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! own-store pushed-repo!]]
   [ai.miniforge.release-executor.git :as git]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pinned-git!
  "Run git in `dir` with objects pinned as push-commit! pins them
   (`git/pinned-object-args` and `git/pinned-object-env`), as the fix
   loop's object reads run, and without the repository-binding
   variables; returns trimmed stdout."
  [dir & args]
  (str/trim (str (:out (apply process/sh
                              {:dir (str dir)
                               :env (merge (git-env/without-repository-env (System/getenv))
                                           git/pinned-object-env)}
                              "git" (concat git/pinned-object-args args))))))

(defn- ^{:stratum 0} graft-file!
  "Write `worktree`'s .git/info/grafts so commit `child` has the parents
   `parent` and `extra`; returns the file's path."
  [worktree child parent extra]
  (let [grafts (str (fs/path worktree ".git" "info" "grafts"))]
    (spit grafts (str child " " parent " " extra "\n"))
    grafts))

(def ^{:stratum 0} graph-position-bytes
  "Bytes of a parent's position in a commit-graph record."
  4)

(def ^{:stratum 0} graph-generation-bytes
  "Bytes of the generation data in a commit-graph record."
  8)

(defn- ^{:stratum 0} replace-parent!
  "Give commit `child` in `worktree` the second parent `extra` with a
   replace ref (`git replace --graft`), as a process that can write the
   git dir could."
  [worktree child extra]
  (git! worktree "replace" "--graft" child (git! worktree "rev-parse" (str child "^")) extra))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} graft-parent!
  "Give commit `child` in `worktree` the second parent `extra` with a
   .git/info/grafts line, as a process that can write the git dir could."
  [worktree child extra]
  (graft-file! worktree child (git! worktree "rev-parse" (str child "^")) extra))

(defn- ^{:stratum 1} bitmap-parent!
  "Give commit `child` in `worktree` the second parent `extra` in a pack
   bitmap, as a process that can write the git dir could: under a graft,
   pack every object with a bitmap index, then remove the graft. The
   objects stay as they are."
  [worktree child extra]
  (let [grafts (graft-file! worktree child (git! worktree "rev-parse" (str child "^")) extra)]
    (process/sh {:dir (str worktree) :env (git-env/without-repository-env (System/getenv)) :in ""}
                "git" "pack-objects" "--revs" "--all" "--write-bitmap-index" "-q" ".git/objects/pack/pack")
    (fs/delete grafts)))

(defn- ^{:stratum 1} graph-parent!
  "Give commit `child` in `worktree` the second parent `extra` in the
   commit-graph file, as a process that can write the git dir could; the
   objects stay as they are. The file lists its commits' ids in order,
   then one record per commit: tree id, first parent and second parent
   (a position in that list each), and the generation."
  [worktree child extra]
  (git! worktree "tag" "graph-extra" extra)
  (git! worktree "commit-graph" "write" "--reachable")
  (let [ids    (vec (sort (str/split-lines (git! worktree "rev-list" "--all"))))
        width  (quot (count child) 2)
        size   (+ width graph-position-bytes graph-position-bytes graph-generation-bytes)
        graph  (fs/path worktree ".git" "objects" "info" "commit-graph")
        data   (java.nio.file.Files/readAllBytes graph)
        hex    (apply str (map (partial format "%02x") data))
        ids-at (quot (str/index-of hex (first ids)) 2)
        record (+ ids-at (* width (count ids)) (* size (.indexOf ids child)))
        second-parent (+ record width graph-position-bytes)]
    (git! worktree "tag" "-d" "graph-extra")
    (.putInt (java.nio.ByteBuffer/wrap data) (int second-parent) (int (.indexOf ids extra)))
    (fs/delete graph)
    (java.nio.file.Files/write graph data (make-array java.nio.file.OpenOption 0))))

(defn- ^{:stratum 1} graph-tree!
  "Make the commit-graph file of `worktree` record `tree` as commit
   `child`'s root tree, as a process that can write the git dir could;
   the objects stay as they are. See graph-parent! for the layout."
  [worktree child tree]
  (git! worktree "tag" "graph-child" child)
  (git! worktree "commit-graph" "write" "--reachable")
  (let [ids    (vec (sort (str/split-lines (git! worktree "rev-list" "--all"))))
        width  (quot (count child) 2)
        size   (+ width graph-position-bytes graph-position-bytes graph-generation-bytes)
        graph  (fs/path worktree ".git" "objects" "info" "commit-graph")
        data   (java.nio.file.Files/readAllBytes graph)
        hex    (apply str (map (partial format "%02x") data))
        ids-at (quot (str/index-of hex (first ids)) 2)
        record (+ ids-at (* width (count ids)) (* size (.indexOf ids child)))
        raw    (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16)) (partition 2 tree)))]
    (git! worktree "tag" "-d" "graph-child")
    (System/arraycopy raw 0 data record width)
    (fs/delete graph)
    (java.nio.file.Files/write graph data (make-array java.nio.file.OpenOption 0))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} push-commit-sends-only-the-commit-s-own-parents-test
  (doseq [[source give-parent!] [["a replace ref" replace-parent!]
                                  ["a graft" graft-parent!]
                                  ["the commit-graph file" graph-parent!]
                                  ["a pack bitmap" bitmap-parent!]]]
    (testing (str "a second parent that " source " gives the commit is neither read nor pushed")
      (let [{:keys [base worktree remote]} (pushed-repo! "release-push-parents-")]
        (try
          (let [fix      (commit-text! worktree "fixed\n")
                intruder (git! worktree "commit-tree" (str fix "^{tree}") "-m" "intruder: fake-credential")]
            (give-parent! worktree fix intruder)
            (is (= "3" (git! worktree "rev-list" "--use-bitmap-index" "--count" fix))
                "git's history walk sees the second parent")
            (is (= "2" (pinned-git! worktree "rev-list" "--count" fix))
                "a walk with objects pinned does not")
            (is (:success? (git/push-commit! worktree fix branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
            (is (= fix (git! remote "rev-parse" branch)))
            (is (= "" (git! remote "cat-file" "-t" intruder)) "the remote never received the second parent"))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 2} push-commit-sends-the-commit-s-own-tree-test
  (testing "a root tree the commit-graph file gives the commit is not pushed, while git's own push sends it"
    (let [{:keys [base worktree remote]} (pushed-repo! "release-push-tree-")
          plain (str (fs/path base "plain.git"))]
      (try
        (git! base "init" "-q" "--bare" plain)
        (git! worktree "remote" "add" "plain" plain)
        (let [init   (git! worktree "rev-parse" "HEAD")
              tip    (commit-text! worktree "tip\n")
              ;; the fix's real tree is init's, which the remote holds
              fix    (git! worktree "commit-tree" (str init "^{tree}") "-p" tip "-m" "fix")
              cred   (str (fs/path base "cred"))
              blob   (do (spit cred "fake-credential\n") (git! worktree "hash-object" "-w" cred))
              forged (str/trim (:out (process/sh {:dir (str worktree) :in (str "100644 blob " blob "\tsecret.txt\n")
                                                  :env (git-env/without-repository-env (System/getenv))}
                                                 "git" "mktree")))]
          (git! worktree "push" "-q" "origin" branch)
          (git! worktree "push" "-q" "plain" branch)
          (graph-tree! worktree fix forged)
          (is (:success? (git/push-commit! worktree fix branch nil nil (own-store worktree) (git! remote "rev-parse" branch))))
          (is (= fix (git! remote "rev-parse" branch)))
          (is (= "" (git! remote "cat-file" "-t" blob)) "the pinned push did not send the forged tree's blob")
          (git! worktree "push" "-q" "plain" (str fix ":refs/heads/" branch))
          (is (= "blob" (git! plain "cat-file" "-t" blob)) "git's own push, to a second remote, sent it"))
        (finally (fs/delete-tree base))))))
