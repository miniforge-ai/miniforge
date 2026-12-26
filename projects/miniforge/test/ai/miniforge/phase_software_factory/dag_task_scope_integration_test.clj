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
(ns ai.miniforge.phase-software-factory.dag-task-scope-integration-test
  "A DAG task's files reach its implementer with their contents. The
   task's input comes from its producer, `dag-sub-workflow/task-sub-input`,
   and the host worktree is a real git repository."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.workflow.dag-sub-workflow :as dag-sub-workflow])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private task-def
  "A plan task that names its one file."
  {:task/id (random-uuid)
   :task/description "Change a"
   :task/type :implement
   :task/exclusive-files ["src/a.clj"]
   :task/acceptance-criteria ["a changes"]})

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "dag-task-scope" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [dir]
  (doseq [f (reverse (file-seq (io/file dir)))]
    (io/delete-file f true)))

(defn- ^{:stratum 0} git!
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null"
                                      "-c" "user.name=Test" "-c" "user.email=test@example.com"
                                      "-c" "commit.gpgsign=false" "-c" "init.defaultBranch=main"
                                      (concat args [:dir dir]))]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} shown
  "The contents of `path` among the task's existing files."
  [task path]
  (keep #(when (= path (:path %)) (:content %)) (:task/existing-files task)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-ctx
  "An implement context for the DAG task, its worktree at `worktree-path`."
  [worktree-path]
  {:execution/id (random-uuid)
   :execution/environment-id "env-1"
   :execution/worktree-path worktree-path
   :execution/input (dag-sub-workflow/task-sub-input task-def)
   :execution/metrics {:tokens 0 :duration-ms 0}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-local-dag-task-shows-its-file-s-contents
  (testing "given a DAG task's input, whose files are at its top level and
            not under :context → the implementer is shown the file's contents"
    (let [dir (temp-dir)]
      (try
        (io/make-parents (io/file dir "src" "a.clj"))
        (spit (io/file dir "src" "a.clj") "(ns a) ;; host")
        (git! dir "init" "-q")
        (git! dir "add" ".")
        (git! dir "commit" "-q" "-m" "host")
        (let [ctx            (task-ctx dir)
              {:keys [task]} (implement/build-implement-task ctx)]
          (is (= ["src/a.clj"] (get-in ctx [:execution/input :files-in-scope])))
          (is (nil? (get-in ctx [:execution/input :context])))
          (is (some #(str/includes? % ";; host") (shown task "src/a.clj"))))
        (finally (delete-tree! dir))))))

(deftest ^{:stratum 2} test-a-governed-dag-task-reads-its-file-in-the-capsule
  (testing "given a governed DAG task whose host worktree has no repository →
            the file is read in the capsule's checkout and shown"
    (let [dir      (temp-dir)
          checkout (temp-dir)
          commands (atom [])
          ;; Runs each command with `sh -c` in the opts' workdir, as the OCI
          ;; and Kubernetes executors run it in a capsule, and answers as
          ;; `dag-executor/execute!` does: an ok result with the exit code
          ;; and output.
          exec     (fn [_executor _env-id command {:keys [workdir]}]
                     (swap! commands conj command)
                     (let [{:keys [exit out]} (shell/sh "sh" "-c" command :dir workdir)]
                       {:ok? true :data {:exit-code exit :stdout out}}))]
      (try
        (io/make-parents (io/file checkout "src" "a.clj"))
        (spit (io/file checkout "src" "a.clj") "(ns a) ;; capsule")
        (let [ctx            (assoc (task-ctx dir)
                                    :execution/mode :governed
                                    :execution/executor ::capsule
                                    :execution/execute-fn exec
                                    :execution/capsule-workdir checkout)
              {:keys [task]} (implement/build-implement-task ctx)]
          (is (= ["(ns a) ;; capsule"] (shown task "src/a.clj")))
          (is (some #(str/includes? % "src/a.clj") @commands)))
        (finally
          (delete-tree! dir)
          (delete-tree! checkout))))))
