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
(ns ai.miniforge.phase-software-factory.implement-context-source-integration-test
  "Where a governed implement takes its context pack from, with a real
   host git repository as the placeholder worktree and a fake capsule exec
   that answers git and runs every other command, the capsule reader's
   script included, with `sh -c` in a temporary capsule checkout. The
   component test stubs the host's commit and the reader; this one reads
   them."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private task-a-sha
  "The commit of the parent task's branch the capsule was cloned at."
  (apply str (repeat 40 "a")))

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "context-source" (make-array FileAttribute 0))))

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

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head` with a clean workspace, whose files
   hash to `blobs`, the ids a checkout of `head` with no filters gives.
   Any other command runs with `sh -c` in the opts' workdir, as the OCI and
   Kubernetes executors run it in a capsule. It answers as
   `dag-executor/execute!` does: an ok result with the exit code and output."
  [head blobs]
  (fn [_executor _env-id command {:keys [workdir]}]
    (cond
      (= command "git rev-parse HEAD")   {:ok? true :data {:exit-code 0 :stdout (str head "\n")}}
      (= command "git status --porcelain") {:ok? true :data {:exit-code 0 :stdout ""}}
      (str/starts-with? command "git hash-object --no-filters -- ")
      {:ok? true :data {:exit-code 0 :stdout (str blobs "\n")}}
      :else
      (let [{:keys [exit out]} (shell/sh "sh" "-c" command :dir workdir)]
        {:ok? true :data {:exit-code exit :stdout out}}))))

(defn- ^{:stratum 0} governed-ctx
  [worktree-path capsule-workdir execute-fn]
  {:execution/id (random-uuid)
   :execution/mode :governed
   :execution/environment-id "capsule-env"
   :execution/executor ::capsule
   :execution/execute-fn execute-fn
   :execution/capsule-workdir capsule-workdir
   :execution/worktree-path worktree-path
   :execution/input {:description "Change a" :title "Change a" :intent "testing"
                     :context {:files-in-scope ["src/a.clj"]}}
   :execution/metrics {:tokens 0 :duration-ms 0}})

(defn- ^{:stratum 0} build-task
  "build-implement-task over `ctx`, recording whether the real host pack
   was built."
  [ctx]
  (let [built? (atom false)
        build! impl-context/build-context-pack]
    (with-redefs [impl-context/build-context-pack (fn [& args] (reset! built? true) (apply build! args))]
      (assoc (implement/build-implement-task ctx) :host-pack-built? @built?))))

(defn- ^{:stratum 0} pack-fields
  "The host pack's fields in `task`: its context pack, repository map and
   index, each nil when absent."
  [task]
  ((juxt :task/context-pack :task/repo-map :task/repo-index) task))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-host-worktree
  "Call `f` with {:path :sha :blob :capsule-dir} of a git repository
   holding one commit of src/a.clj, `blob` being that file's committed id,
   and a capsule checkout holding the agent's src/a.clj, and delete both
   after."
  [f]
  (let [dir         (temp-dir)
        capsule-dir (temp-dir)]
    (try
      (io/make-parents (io/file dir "src" "a.clj"))
      (spit (io/file dir "src" "a.clj") "(ns a) ;; host")
      (io/make-parents (io/file capsule-dir "src" "a.clj"))
      (spit (io/file capsule-dir "src" "a.clj") "(ns a) ;; capsule")
      (git! dir "init" "-q")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "host")
      (f {:path dir :sha (git! dir "rev-parse" "HEAD") :blob (git! dir "rev-parse" "HEAD:src/a.clj")
          :capsule-dir capsule-dir})
      (finally
        (delete-tree! dir)
        (delete-tree! capsule-dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-host-worktree-s-commit-is-read-from-git
  (with-host-worktree
    (fn [{:keys [path sha]}]
      (testing "given a repository → its checked-out commit"
        (is (= sha (impl-context/host-head path))))
      (testing "given a directory that is not a repository → none"
        (let [dir (temp-dir)]
          (try (is (nil? (impl-context/host-head dir)))
               (finally (delete-tree! dir)))))
      (testing "given a repository with no commit, where rev-parse prints HEAD
                and fails → none"
        (let [dir (temp-dir)]
          (try (git! dir "init" "-q")
               (is (nil? (impl-context/host-head dir)))
               (finally (delete-tree! dir))))))))

(deftest ^{:stratum 2} test-a-governed-chain-gets-the-host-pack-only-at-the-capsule-s-bytes
  (with-host-worktree
    (fn [{:keys [path sha blob capsule-dir]}]
      (let [ctx #(governed-ctx path capsule-dir (capsule % blob))]
        (testing "given task B's placeholder at the host's commit and its capsule
                  at task A's → no host pack, and its files read from the capsule's checkout"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx task-a-sha))]
            (is (= :capsule context-source))
            (is (not host-pack-built?))
            (is (= [nil nil nil] (pack-fields task)))
            (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task))))))
        (testing "given a placeholder at the capsule's commit → the host pack's map, index and context"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is (= :worktree context-source))
            (is host-pack-built?)
            (is (every? some? (pack-fields task)))))
        (testing "given a placeholder at the capsule's commit whose file was changed
                  after checkout → the pack is built and not used"
          (spit (io/file path "src" "a.clj") "(ns a) ;; changed on the host")
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is host-pack-built?)
            (is (= :capsule context-source))
            (is (= [nil nil nil] (pack-fields task)))))))))
