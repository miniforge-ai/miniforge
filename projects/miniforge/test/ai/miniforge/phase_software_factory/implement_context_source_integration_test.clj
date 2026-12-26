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
   that answers status and runs every other command, `git
   hash-object` and the capsule reader's script included, with `sh -c` in
   a temporary capsule checkout. The component test stubs the host's git,
   the capsule's hashes and the reader; this one runs them."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.release-executor.interface :as release-executor])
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
  "git with ARGS in DIR, with `release-executor/local-git-env`: a git hook
   that runs the test exports GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE,
   and a git that inherits them acts on the hook's repository."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null"
                                      "-c" "user.name=Test" "-c" "user.email=test@example.com"
                                      "-c" "commit.gpgsign=false" "-c" "init.defaultBranch=main"
                                      (concat args [:dir dir :env (release-executor/local-git-env)]))]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head` whose git status reads clean and
   whose index lists no flag, as a checkout filter can leave it whatever
   its files hold. Any other command, `git hash-object` included, and
   every command for a nil `head`, runs with `sh -c` in the opts' workdir,
   as the OCI and Kubernetes executors run it in a capsule, without a git
   hook's GIT_DIR, which no capsule has. It answers as
   `dag-executor/execute!` does: an ok result with the exit code and
   output."
  [head]
  (fn [_executor _env-id command {:keys [workdir]}]
    (cond
      (and head (str/includes? command "'status'"))
      {:ok? true :data {:exit-code 0 :stdout (str "# branch.oid " head "\n# branch.head main\n")}}
      (and head (str/includes? command "'ls-files'"))
      {:ok? true :data {:exit-code 0 :stdout "H src/a.clj\nH src/b.clj\n"}}
      :else
      (let [{:keys [exit out]} (shell/sh "sh" "-c" command
                                         :dir workdir :env (release-executor/local-git-env))]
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-host-worktree
  "Call `f` with {:path :sha :capsule-dir} of a git repository holding one
   commit of src/a.clj and src/b.clj, and a capsule checkout holding the
   same bytes, and delete both after."
  [f]
  (let [dir         (temp-dir)
        capsule-dir (temp-dir)]
    (try
      (doseq [root [dir capsule-dir] [file text] {"a.clj" "(ns a)" "b.clj" "(ns b)"}]
        (io/make-parents (io/file root "src" file))
        (spit (io/file root "src" file) text))
      (git! dir "init" "-q")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "host")
      (f {:path dir :sha (git! dir "rev-parse" "HEAD") :capsule-dir capsule-dir})
      (finally
        (delete-tree! dir)
        (delete-tree! capsule-dir)))))

(deftest ^{:stratum 1} test-a-capsule-s-config-and-index-flags-do-not-hide-a-change
  (let [dir (temp-dir)]
    (try
      (io/make-parents (io/file dir "src" "a.clj"))
      (spit (io/file dir "src" "a.clj") "(ns a)")
      (git! dir "init" "-q")
      (git! dir "add" ".")
      (git! dir "commit" "-q" "-m" "capsule")
      (let [target {:execute-fn (capsule nil) :executor ::capsule :env-id "capsule-env" :workdir dir}]
        (testing "given a clean capsule checkout → its commit"
          (is (= (git! dir "rev-parse" "HEAD") (impl-context/capsule-head target))))
        (testing "given status.showUntrackedFiles=no and an untracked file → no commit"
          (git! dir "config" "status.showUntrackedFiles" "no")
          (spit (io/file dir "new.clj") "(ns new)")
          (is (nil? (impl-context/capsule-head target)))
          (io/delete-file (io/file dir "new.clj")))
        (testing "given a tracked file marked skip-worktree and changed, which status
                  does not list → no commit"
          (git! dir "update-index" "--skip-worktree" "src/a.clj")
          (spit (io/file dir "src" "a.clj") "(ns a) ;; changed")
          (is (nil? (impl-context/capsule-head target)))))
      (finally
        (delete-tree! dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-host-worktree-s-commit-is-read-from-git
  (with-host-worktree
    (fn [{:keys [path sha]}]
      (testing "given a repository → its checked-out commit"
        (is (= sha (impl-context/host-head path))))
      (testing "given an untracked file, which the pack never reads → its commit still"
        (spit (io/file path "notes.txt") "scratch")
        (is (= sha (impl-context/host-head path))))
      (testing "given a tracked file changed after checkout → none"
        (spit (io/file path "src" "b.clj") "(ns b) ;; changed")
        (is (nil? (impl-context/host-head path))))
      (testing "given a tracked file marked assume-unchanged and changed, which
                status does not list → none"
        (git! path "checkout" "--" "src/b.clj")
        (git! path "update-index" "--assume-unchanged" "src/a.clj")
        (spit (io/file path "src" "a.clj") "(ns a) ;; changed")
        (is (nil? (impl-context/host-head path))))
      (testing "given a directory that is not a repository → none"
        (let [dir (temp-dir)]
          (try (is (nil? (impl-context/host-head dir)))
               (finally (delete-tree! dir)))))
      (testing "given a repository with no commit, whose status names the
                commit `(initial)` → none"
        (let [dir (temp-dir)]
          (try (git! dir "init" "-q")
               (is (nil? (impl-context/host-head dir)))
               (finally (delete-tree! dir))))))))

(deftest ^{:stratum 2} test-a-governed-chain-gets-the-host-pack-only-at-the-capsule-s-bytes
  (with-host-worktree
    (fn [{:keys [path sha capsule-dir]}]
      (let [ctx #(governed-ctx path capsule-dir (capsule %))]
        (testing "given a placeholder at the capsule's commit and the same bytes on
                  both sides → the host pack's repository map"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is (= :worktree context-source))
            (is host-pack-built?)
            (is (some? (:task/repo-map task)))))
        (testing "given the capsule's file changed while its git still reads clean at
                  that commit → the pack is built and not used"
          (spit (io/file capsule-dir "src" "a.clj") "(ns a) ;; capsule")
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is host-pack-built?)
            (is (= :capsule context-source))
            (is (nil? (:task/repo-map task)))))
        (testing "given task B's placeholder at the host's commit and its capsule
                  at task A's → no host pack, and its files read from the capsule's checkout"
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx task-a-sha))]
            (is (= :capsule context-source))
            (is (not host-pack-built?))
            (is (nil? (:task/repo-map task)))
            (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task))))))
        (testing "given a placeholder at the capsule's commit with a tracked file the
                  pack does not hold changed on the host → no pack built, since its
                  map would count that file"
          (spit (io/file capsule-dir "src" "a.clj") "(ns a)")
          (spit (io/file path "src" "b.clj") "(ns b) ;; changed on the host")
          (let [{:keys [task context-source host-pack-built?]} (build-task (ctx sha))]
            (is (not host-pack-built?))
            (is (= :capsule context-source))
            (is (nil? (:task/repo-map task)))))))))
