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
(ns ai.miniforge.agent.implementer.collect-test
  "An implementer session's collected artifact never lists the session's
   own checkpoint, in a repository that does not ignore `.miniforge/`.
   The PR monitor's fix loop writes, commits and pushes every collected
   file, so the checkpoint would otherwise land on the PR's branch."
  (:require
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer.collect :as sut]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private task-file
  "The one file the session writes as its task work."
  {:path "src/a.clj" :content "(ns a)" :action :create})

(defn- ^{:stratum 0} git!
  "Run git in `dir` with hooks and signing off, so the host's git config
   cannot fail a fixture commit."
  [dir & args]
  (apply shell/sh "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
         "-c" "user.email=test@test" "-c" "user.name=test" "-C" dir args))

(defn- ^{:stratum 0} local-exec
  "A capsule executor that runs each command with sh in its :workdir on
   this host, so the capsule collection path reads the same repository."
  [_executor _env-id command {:keys [workdir]}]
  (let [{:keys [exit out]} (shell/sh "sh" "-c" command :dir workdir)]
    {:ok? (zero? exit) :data {:exit-code exit :stdout out}}))

(defn- ^{:stratum 0} session!
  "Do in `dir` what an implementer session does: snapshot the tree, write
   `files` (file entries) and the session checkpoint. Returns the
   pre-session snapshot."
  [dir files]
  (let [pre (file-artifacts/snapshot-working-dir dir)]
    (doseq [{:keys [path content]} files]
      (io/make-parents (io/file dir path))
      (spit (io/file dir path) content))
    (#'impl-session/write-session-checkpoint! dir "session-1")
    pre))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo
  "A temp git repository with one commit of README. It has no ignore rule
   for `.miniforge/`, and the host's global excludes file is not read."
  []
  (let [dir (str (fs/create-temp-dir {:prefix "implementer-collect-"}))]
    (git! dir "init" "-q")
    (git! dir "config" "core.excludesFile" "/dev/null")
    (spit (io/file dir "README") "readme")
    (git! dir "add" "README")
    (git! dir "commit" "-q" "-m" "base")
    dir))

(deftest ^{:stratum 1} the-checkpoint-is-never-written-through-a-link-test
  (doseq [[link to] [[".miniforge" "cfg"] [".miniforge" :out] [impl-session/session-checkpoint-path :out-file]]]
    (testing (str link " committed as a link to " to ": no checkpoint is written or read through it")
      (let [base (fs/create-temp-dir {:prefix "checkpoint-link-"})
            wt (str (fs/create-dirs (fs/path base "wt")))
            out (fs/create-dirs (fs/path base "out"))]
        (try
          (spit (str (fs/path out "file")) "outside\n")
          (spit (str (fs/create-dirs (fs/path wt "cfg")) "/keep.edn") "{}\n")
          (fs/create-dirs (fs/parent (fs/path wt link)))
          (fs/create-sym-link (fs/path wt link) (get {:out (str out) :out-file (str (fs/path out "file"))} to to))
          (doseq [args [["init" "-q"] ["config" "core.excludesFile" "/dev/null"] ["add" "-A"] ["commit" "-qm" "base"]]]
            (apply git! wt args))
          (#'impl-session/write-session-checkpoint! wt "a-session-id")
          (is (nil? (#'impl-session/read-session-checkpoint wt)))
          (is (= "" (:out (git! wt "-c" "core.excludesFile=/dev/null" "status" "--porcelain"))))
          (is (= ["file"] (map (comp str fs/file-name) (fs/list-dir out))))
          (is (= "outside\n" (slurp (str (fs/path out "file")))))
          (finally (fs/delete-tree base)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} session-checkpoint-is-not-collected-test
  (let [dir (repo)]
    (try
      (let [pre (session! dir [task-file])]
        (testing "given no ignore rule for .miniforge/ → git does not ignore the checkpoint"
          (is (= "" (:out (git! dir "check-ignore" impl-session/session-checkpoint-path)))))
        (testing "given a session that wrote its checkpoint and one file → only that file"
          (is (= [task-file] (:code/files (sut/collect-session-artifact {} :local dir pre nil true)))))
        (testing "given the same session in a capsule → only that file"
          (is (= [task-file]
                 (:code/files (sut/collect-session-artifact
                               {:execution/execute-fn local-exec :execution/capsule-workdir dir}
                               :capsule dir pre nil true))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} capsule-files-are-collected-from-the-capsule-checkout-test
  (let [dir (repo)]
    (try
      (spit (io/file dir "earlier.clj") "(ns earlier)")
      (let [pre (session! dir [task-file])
            collect #(:code/files (sut/collect-session-artifact
                                   {:execution/execute-fn local-exec :execution/capsule-workdir dir}
                                   :capsule "/nonexistent/host-worktree" pre nil %))]
        (testing "given a governed run's host worktree as the working dir → the capsule checkout's promoted tree, earlier work included"
          (is (= #{"earlier.clj" "src/a.clj"} (set (map :path (collect true))))))
        (testing "given a call that failed → the same, since the session wrote a file in the capsule's checkout"
          (is (= #{"earlier.clj" "src/a.clj"} (set (map :path (collect false)))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} checkpoint-alone-is-no-artifact-test
  (testing "given a session that wrote only its checkpoint → no artifact"
    (let [dir (repo)]
      (try
        (is (nil? (sut/collect-session-artifact {} :local dir (session! dir []) nil true)))
        (finally (fs/delete-tree dir))))))
