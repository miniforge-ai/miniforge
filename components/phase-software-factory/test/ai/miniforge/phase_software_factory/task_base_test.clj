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
(ns ai.miniforge.phase-software-factory.task-base-test
  "The change's diff against the commit the task started from, and the
   reviewer task that carries it. Integration test: each case builds a
   real git repo in a temp directory and runs git against it."
  (:require
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.phase-software-factory.task-base :as task-base]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private base-files
  "The files the task's base commit holds. `src/i.clj` is one a glob
   reading of `src/[id].clj` would match."
  {"src/a.clj"    "(ns a)\n(def x 1)\n"
   "src/[id].clj" "(ns id)\n(def y 1)\n"
   "src/i.clj"    "(ns i)\n(def z 1)\n"})

(def ^{:stratum 0} ^:private task-files
  "The files the task commit writes: it modifies every base file and
   creates `src/new.clj`."
  {"src/a.clj"    "(ns a)\n(def x 2)\n"
   "src/[id].clj" "(ns id)\n(def y 2)\n"
   "src/i.clj"    "(ns i)\n(def z 2)\n"
   "src/new.clj"  "(ns new)\n"})

(defn- ^{:stratum 0} git!
  "Trimmed output of git in DIR; throws when git fails."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@t"
                                      "-c" "commit.gpgsign=false" (concat args [:dir dir]))]
    (when-not (zero? exit)
      (throw (ex-info "git failed in test fixture" {:args args :exit exit :err err})))
    (str/trim out)))

(defn- ^{:stratum 0} write-files!
  [dir files]
  (doseq [[path content] files]
    (fs/create-dirs (fs/parent (fs/path dir path)))
    (spit (str (fs/path dir path)) content)))

(def ^{:stratum 0} ^:private missing-sha
  "A well-formed commit id that names no commit in the test repo."
  "0000000000000000000000000000000000000000")

(defn- ^{:stratum 0} worktree-ctx
  [dir metadata files]
  {:execution/input {:title "t" :description "d"}
   :execution/worktree-path dir
   :execution/environment-metadata metadata
   :execution/phase-results {:implement {:artifact {:code/files files}}}})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-repo
  "A repo whose branch `base` holds `base-files` and whose HEAD is a task
   commit holding `task-files`. Returns {:dir :base-sha}."
  []
  (let [dir (str (fs/create-temp-dir {:prefix "task-base-"}))]
    (git! dir "init" "-q")
    (write-files! dir base-files)
    (git! dir "add" ".")
    (git! dir "commit" "-qm" "base")
    (git! dir "branch" "base")
    (let [base-sha (git! dir "rev-parse" "HEAD")]
      (write-files! dir task-files)
      (git! dir "add" ".")
      (git! dir "commit" "-qm" "task")
      {:dir dir :base-sha base-sha})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} base-diff-is-the-change-to-files-the-base-had-test
  (let [{:keys [dir base-sha]} (task-repo)
        diff-of (fn [metadata paths]
                  (task-base/base-diff (worktree-ctx dir metadata []) paths))]
    (try
      (testing "given a modified file and a created one → the modified file's diff alone"
        (let [diff (diff-of {:base-sha base-sha} ["src/a.clj" "src/new.clj"])]
          (is (str/includes? diff "-(def x 1)"))
          (is (str/includes? diff "+(def x 2)"))
          (is (not (str/includes? diff "src/new.clj")))
          (is (not (str/includes? diff "src/i.clj")) "a path not asked for is left out")))
      (testing "given a path with glob characters → that file alone"
        (let [diff (diff-of {:base-sha base-sha} ["src/[id].clj"])]
          (is (str/includes? diff "+(def y 2)"))
          (is (not (str/includes? diff "src/i.clj")))))
      (testing "given a base commit git cannot find → the diff against the base branch"
        (is (str/includes? (diff-of {:base-sha missing-sha :base-branch "base"} ["src/a.clj"])
                           "+(def x 2)")))
      (testing "given only a created file, no ref git can use, or no worktree → nil"
        (is (nil? (diff-of {:base-sha base-sha} ["src/new.clj"])))
        (is (nil? (diff-of {:base-branch "no-such-branch"} ["src/a.clj"])))
        (is (nil? (task-base/base-diff (worktree-ctx nil {:base-sha base-sha} [])
                                       ["src/a.clj"]))))
      (finally
        (fs/delete-tree dir)))))

(deftest ^{:stratum 2} review-task-carries-the-base-diff-test
  (let [{:keys [dir base-sha]} (task-repo)
        changed [{:path "src/a.clj" :action :modify :content (task-files "src/a.clj")}]]
    (try
      (testing "given implement modified a file the base had → the reviewer task carries its diff"
        (with-redefs [phase/load-and-filter-behaviors (constantly nil)]
          (is (str/includes? (-> (worktree-ctx dir {:base-sha base-sha} changed)
                                 review-task/build-review-task
                                 (get-in [:task :task/base-diff]))
                             "+(def x 2)"))))
      (finally
        (fs/delete-tree dir)))))
