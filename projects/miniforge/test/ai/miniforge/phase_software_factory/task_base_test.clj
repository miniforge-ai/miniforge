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
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.phase-software-factory.task-base :as task-base]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.subprocess.interface :as subprocess]))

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
  "Trimmed output of git in DIR, run without the repository variables;
   throws when git fails."
  [dir & args]
  (let [env                    (release-executor/without-repository-env (System/getenv))
        {:keys [exit out err]} (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@t"
                                      "-c" "commit.gpgsign=false" (concat args [:dir dir :env env]))]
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

(defn- ^{:stratum 0} capsule-ctx
  "A governed run's context: git runs through the executor in CAPSULE,
   while the host worktree is HOST."
  [host capsule base-sha]
  {:execution/worktree-path         host
   :execution/environment-metadata  {:base-sha base-sha}
   :execution/executor              ::capsule
   :execution/environment-id        "env-1"
   :execution/capsule-workdir       "/workspace"
   :execution/execute-fn            (fn [_executor _env-id command _opts]
                                      (let [r (shell/sh "sh" "-c" command :dir capsule)]
                                        {:ok? true :data {:exit-code (:exit r) :stdout (:out r)}}))})

(defn- ^{:stratum 0} hook-env
  "This process's environment as a git hook running in OTHER leaves it."
  [other]
  (assoc (release-executor/without-repository-env (System/getenv))
         "GIT_DIR"        (str (fs/path other ".git"))
         "GIT_WORK_TREE"  (str other)
         "GIT_INDEX_FILE" (str (fs/path other ".git" "index"))))

(defn- ^{:stratum 0} inheriting
  "A stand-in for `subprocess/run-bounded` (REAL) under which a command
   given no :env inherits ENV, as it would inherit a hook's environment."
  [real env]
  (fn [argv opts]
    (real argv (update opts :env #(or % env)))))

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
        diff-of (fn [ctx paths] (task-base/base-diff nil ctx paths))
        ctx     (worktree-ctx dir {:base-sha base-sha} [])]
    (try
      (testing "given a modified file and a created one → the modified file's diff alone"
        (let [diff (diff-of ctx ["src/a.clj" "src/new.clj"])]
          (is (str/includes? diff "-(def x 1)"))
          (is (str/includes? diff "+(def x 2)"))
          (is (not (str/includes? diff "src/new.clj")))
          (is (not (str/includes? diff "src/i.clj")) "a path not asked for is left out")))
      (testing "given a path with glob characters → that file alone"
        (let [diff (diff-of ctx ["src/[id].clj"])]
          (is (str/includes? diff "+(def y 2)"))
          (is (not (str/includes? diff "src/i.clj")))))
      (testing "given recorded base refs whose first names no commit → the diff against the next"
        (is (str/includes? (diff-of (assoc (worktree-ctx dir {} []) :execution/task-base-refs [missing-sha "base"])
                                    ["src/a.clj"])
                           "+(def x 2)")))
      (testing "given only a created file, no ref git can use, or no worktree → nil"
        (is (nil? (diff-of ctx ["src/new.clj"])))
        (is (nil? (diff-of (assoc (worktree-ctx dir {} []) :execution/task-base-refs ["no-such-branch"])
                           ["src/a.clj"])))
        (is (nil? (diff-of (worktree-ctx nil {:base-sha base-sha} []) ["src/a.clj"]))))
      (finally
        (fs/delete-tree dir)))))

(deftest ^{:stratum 2} a-resumed-run-diffs-from-the-recorded-base-test
  (let [{:keys [dir base-sha]} (task-repo)
        checkpoint (git! dir "rev-parse" "HEAD")
        _          (spit (str (fs/path dir "src/a.clj")) "(ns a)\n(def x 2)\n(def v 3)\n")
        ctx        (assoc (worktree-ctx dir {:base-sha checkpoint} []) :execution/task-base-refs [base-sha])
        diff       (str (task-base/base-diff nil ctx ["src/a.clj"]))]
    (try
      (testing "given a resumed run whose environment base is its restored checkpoint → earlier edits stay in the diff"
        (is (str/includes? diff "+(def x 2)"))
        (is (str/includes? diff "+(def v 3)")))
      (finally
        (fs/delete-tree dir)))))

(deftest ^{:stratum 2} a-governed-run-diffs-in-the-capsule-test
  (let [{:keys [dir base-sha]} (task-repo)
        host (str (fs/create-temp-dir {:prefix "task-base-host-"}))]
    (try
      (testing "given a governed run whose host worktree holds no change → the capsule's diff"
        (is (str/includes? (str (task-base/base-diff nil (capsule-ctx host dir base-sha) ["src/a.clj"]))
                           "+(def x 2)")))
      (finally
        (fs/delete-tree dir)
        (fs/delete-tree host)))))

(deftest ^{:stratum 2} test-a-git-hook-environment-does-not-redirect-the-diff
  (let [{:keys [dir base-sha]} (task-repo)
        other (str (fs/create-temp-dir {:prefix "task-base-hook-"}))
        env   (hook-env other)
        ctx   (worktree-ctx dir {:base-sha base-sha} [])]
    (try
      (git! other "init" "-q")
      (with-redefs [subprocess/run-bounded         (inheriting subprocess/run-bounded env)
                    release-executor/local-git-env (fn [] (release-executor/without-repository-env env))]
        (testing "given this process runs inside a git hook of another repository → the worktree's diff"
          (is (str/includes? (str (task-base/base-diff nil ctx ["src/a.clj"])) "+(def x 2)")))
        (testing "given a git that inherits the hook's variables → it reads the other repository instead"
          (is (nil? (gate/change-diff nil ctx ["src/a.clj"])))))
      (finally
        (fs/delete-tree dir)
        (fs/delete-tree other)))))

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
