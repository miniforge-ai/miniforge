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
(ns changed-tests-test
  "Pins `changed-tests`: which files count as changed since the stable tag,
   in a real repository, and which suites `bb test` then runs."
  (:require [ai.miniforge.bb-test-runner.interface :as bb-test-runner]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [changed-tests :as sut]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [task-messages :as msg]
            [test-runner]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` with no config but the repository's, and without the
   variables of a hook that runs this test."
  [dir & args]
  (p/check (apply p/sh {:dir (str dir)
                        :env {"PATH" (System/getenv "PATH")
                              "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"
                              "GIT_AUTHOR_NAME" "t" "GIT_AUTHOR_EMAIL" "t@example.com"
                              "GIT_COMMITTER_NAME" "t" "GIT_COMMITTER_EMAIL" "t@example.com"}}
                  "git" args)))

(defn- ^{:stratum 0} write!
  [dir path]
  (let [file (fs/path dir path)]
    (fs/create-dirs (fs/parent file))
    (spit (str file) (str path "\n") :append true)))

(defn- ^{:stratum 0} changed-in
  "The changed paths of the repository at `dir` as a set, or nil. Git's
   errors are not printed."
  [dir]
  (binding [*err* (java.io.StringWriter.)]
    (some-> (sut/changed-paths dir) set)))

(defn- ^{:stratum 0} run-changed
  "Run `bb test` with `changed` as the changed paths and `exit` as the exit
   code of the stable-derived tests. Returns the commands and suites it ran,
   in order, the exit code it ended with, and what it printed."
  [changed exit]
  (let [ran (atom [])
        code (atom nil)
        out (with-out-str
              (with-redefs [sut/changed-paths (fn [_dir] changed)
                            sut/exit! #(reset! code %)
                            test-runner/run-stream! (fn [& command] (swap! ran conj command) exit)
                            test-runner/development #(swap! ran conj :development)]
                (sut/run-changed!)))]
    {:ran @ran :exit @code :out (str/trim out)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} commit!
  "Commit a change to `path` in `dir`."
  [dir path]
  (write! dir path)
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "-m" path))

(deftest ^{:stratum 1} test-bb-test-runs-the-development-tests-when-they-are-needed
  (let [stable ["bb" "scripts/test-since-stable.bb"]
        skipped (msg/t :changed-tests/development-skipped)]
    (testing "given a change they cover → both suites run"
      (is (= {:ran [stable :development] :exit nil :out ""} (run-changed ["tasks/a.clj"] 0))))
    (testing "given no change they cover → they are skipped, and it says so"
      (is (= {:ran [stable] :exit nil :out skipped} (run-changed ["components/x/src/a.clj"] 0)))
      (is (= {:ran [stable] :exit nil :out skipped} (run-changed [] 0))))
    (testing "given no known changes → they run"
      (is (= {:ran [stable :development] :exit nil :out ""} (run-changed nil 0))))
    (testing "given failed project tests → they still run, and it exits with the failure's code"
      (is (= {:ran [stable :development] :exit 3 :out ""} (run-changed ["tasks/a.clj"] 3)))
      (is (= {:ran [stable] :exit 3 :out skipped} (run-changed [] 3))))))

(defn- ^{:stratum 1} with-repository
  "Call `f` with a new repository whose one commit holds `kept.txt` and
   `tasks/moved.clj`."
  [f]
  (fs/with-temp-dir [dir {}]
    (git! dir "init" "-q")
    (run! #(write! dir %) ["kept.txt" "tasks/moved.clj" ".gitignore"])
    (spit (str (fs/path dir ".gitignore")) "ignored.txt\n")
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "first")
    (f (str dir))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-kind-of-change-since-the-stable-tag-counts
  (with-repository
    (fn [dir]
      (testing "given no stable tag → unknown"
        (git! dir "tag" "v1")
        (is (nil? (changed-in dir))))
      (git! dir "tag" "stable-1")
      (testing "given no change since the tag → none"
        (is (= #{} (changed-in dir))))
      (write! dir "committed.txt")
      (git! dir "add" "-A")
      (fs/create-dirs (fs/path dir "components"))
      (git! dir "mv" "tasks/moved.clj" "components/moved.clj")
      (git! dir "commit" "-q" "-m" "second")
      (write! dir "staged.txt")
      (git! dir "add" "staged.txt")
      (write! dir "kept.txt")
      (write! dir "development/test/näw test.clj")
      (write! dir "ignored.txt")
      (testing "given committed, moved, staged, edited and new files → each is listed, the ignored one is not"
        (is (= #{"committed.txt" "tasks/moved.clj" "components/moved.clj" "staged.txt" "kept.txt" "development/test/näw test.clj"}
               (changed-in dir))))
      (testing "given a newer stable tag → only what changed since that one"
        (git! dir "tag" "stable-0")
        (is (= #{"staged.txt" "kept.txt" "development/test/näw test.clj"} (changed-in dir))))
      (testing "given a stable tag that HEAD does not descend from → it does not count"
        (git! dir "checkout" "-q" "--orphan" "other")
        (git! dir "commit" "-q" "-m" "unrelated")
        (is (nil? (changed-in dir)))))))

(deftest ^{:stratum 2} test-the-stable-tag-is-the-one-polylith-takes
  (with-repository
    (fn [dir]
      (git! dir "checkout" "-q" "-b" "side")
      (run! #(commit! dir %) ["side.txt" "more.txt" "still-more.txt" "tasks/side.clj"])
      (git! dir "tag" "stable-side")
      ;; Without a stable tag outside HEAD's history, git describe takes the
      ;; first one in the log too.
      (commit! dir "unmerged.txt")
      (git! dir "tag" "stable-unmerged")
      (git! dir "checkout" "-q" "-")
      (commit! dir "main.txt")
      (git! dir "tag" "stable-main")
      (git! dir "merge" "-q" "--no-edit" "stable-side")
      (testing "given a merge of two branches with a stable tag each → the first in `git log` counts, not the one with the fewest commits since"
        (is (= #{"side.txt" "more.txt" "still-more.txt" "tasks/side.clj"} (changed-in dir)))))))

(deftest ^{:stratum 2} test-git-reads-the-repository-it-is-pointed-at
  (with-repository
    (fn [dir]
      (git! dir "tag" "stable-1")
      (testing "given a hook's variables → git gets the environment without them"
        (with-redefs [bb-test-runner/sanitize-git-worktree-env (constantly {"PATH" (System/getenv "PATH") "GIT_DIR" "/nowhere"})]
          (is (nil? (changed-in dir)))))
      (testing "given an index git cannot read → unknown, though the tag is found"
        (spit (str (fs/path dir ".git" "index")) "damaged")
        (is (nil? (changed-in dir)))))))
