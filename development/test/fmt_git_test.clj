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
(ns fmt-git-test
  "`bb fmt:md`, run by bb in a scratch repository, so git's exit codes,
   its quoting of names and its pathspecs are real: `fmt-test` stubs git
   out. Each case starts bb, which takes longer than `fmt-test`'s cases.
   A case that gets as far as formatting puts a `markdownlint` that
   changes nothing first on PATH: a POSIX shell script, for the CI test
   job's Linux runner and macOS."
  (:require [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private bb-config
  "This repository's bb.edn. The development tests run from the repo
   root, and bb run elsewhere reads its tasks from here."
  (.getAbsolutePath (io/file "bb.edn")))

(defn ^{:stratum 0} ^:private scratch!
  "A new temporary directory holding an empty git config file and an
   empty directory `dir`, a repository when REPO? is true, with the
   environment its commands run in: the process's own without its GIT_*
   variables (the pre-commit hook exports GIT_DIR and GIT_INDEX_FILE,
   which aim git at this repository), both config scopes on the empty
   file, git kept from finding a repository above the temporary
   directory, and a commit identity."
  [repo?]
  (let [tmp (.toFile (java.nio.file.Files/createTempDirectory
                      "fmt-git" (into-array java.nio.file.attribute.FileAttribute [])))
        cfg (io/file tmp "gitconfig")
        dir (io/file tmp "dir")
        env (merge (into {} (remove (fn [[k _]] (str/starts-with? k "GIT_"))) (System/getenv))
                   {"GIT_CONFIG_GLOBAL"       (str cfg)
                    "GIT_CONFIG_SYSTEM"       (str cfg)
                    "GIT_CEILING_DIRECTORIES" (str tmp)
                    "GIT_AUTHOR_NAME"         "fmt-test"
                    "GIT_AUTHOR_EMAIL"        "fmt-test@example.invalid"
                    "GIT_COMMITTER_NAME"      "fmt-test"
                    "GIT_COMMITTER_EMAIL"     "fmt-test@example.invalid"})]
    (spit cfg "")
    (.mkdirs dir)
    (when repo?
      (p/sh {:dir dir :env env} "git" "init" "-q" "-b" "main" "."))
    {:tmp tmp :dir dir :env env}))

(defn ^{:stratum 0} ^:private delete-tree!
  "Delete F and everything under it, children first."
  [f]
  (doseq [child (reverse (file-seq (io/file f)))]
    (.delete child)))

(defn ^{:stratum 0} ^:private sh!
  "Run ARGS in SCRATCH's directory and environment; returns
   {:exit :out :err}."
  [{:keys [dir env]} & args]
  (apply p/sh {:dir dir :env env :out :string :err :string} args))

(defn ^{:stratum 0} ^:private write!
  "Write TEXT to the file NAME in SCRATCH's directory."
  [{:keys [dir]} name text]
  (spit (io/file dir name) text))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ^:private git!
  "Run git ARGS in SCRATCH and return its output. Throws on a non-zero
   exit, so a fixture that stops building what a case claims says so."
  [scratch & args]
  (let [{:keys [exit out err]} (apply sh! scratch "git" args)]
    (when-not (zero? exit)
      (throw (ex-info "git fixture command failed" {:args args :exit exit :err err})))
    out))

(deftest ^{:stratum 1} test-a-failed-git-listing-stops-fmt-md
  (testing "given a directory that is not a repository → bb fmt:md exits 1 and names the git command"
    (let [s (scratch! false)]
      (try
        (let [r (sh! s "bb" "--config" bb-config "fmt:md")]
          (is (= 1 (:exit r)) (:err r))
          (is (str/includes? (:out r) "git diff --cached --name-only --diff-filter=ACM -z failed")))
        (finally
          (delete-tree! (:tmp s)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-partially-staged-file-stops-fmt-md-and-changes-nothing
  (testing "given résumé.md staged with an unstaged change → bb fmt:md exits 1, names the file,
            and leaves the index and the working tree as they were"
    (let [s (scratch! true)]
      (try
        (write! s "résumé.md" "# Title\n\nfirst\n")
        (git! s "add" "--" "résumé.md")
        (git! s "commit" "-qm" "base")
        (write! s "résumé.md" "# Title\n\nstaged\n")
        (git! s "add" "--" "résumé.md")
        (write! s "résumé.md" "# Title\n\nunstaged\n")
        (let [index  (git! s "ls-files" "-s" "-z")
              before (slurp (io/file (:dir s) "résumé.md"))
              r      (sh! s "bb" "--config" bb-config "fmt:md")]
          (is (= 1 (:exit r)) (:err r))
          (is (str/includes? (:out r) "résumé.md"))
          (is (= index (git! s "ls-files" "-s" "-z")))
          (is (= before (slurp (io/file (:dir s) "résumé.md")))))
        (finally
          (delete-tree! (:tmp s)))))))

(deftest ^{:stratum 2} test-restaging-a-name-with-glob-characters-stages-only-that-file
  (testing "given notes[1].md staged whole and notes1.md with an unstaged change → bb fmt:md
            formats and restages notes[1].md and leaves notes1.md's change unstaged"
    (let [s   (scratch! true)
          bin (io/file (:tmp s) "bin")
          s   (assoc-in s [:env "PATH"] (str bin java.io.File/pathSeparator (get-in s [:env "PATH"])))]
      (try
        (.mkdirs bin)
        (spit (io/file bin "markdownlint") "#!/bin/sh\nexit 0\n")
        (.setExecutable (io/file bin "markdownlint") true)
        (write! s "notes[1].md" "one\n")
        (write! s "notes1.md" "one\n")
        (git! s "add" "-A")
        (git! s "commit" "-qm" "base")
        (write! s "notes[1].md" "two\n")
        (git! s "--literal-pathspecs" "add" "--" "notes[1].md")
        (write! s "notes1.md" "two\n")
        (let [r (sh! s "bb" "--config" bb-config "fmt:md")]
          (is (zero? (:exit r)) (:err r))
          (is (= "notes[1].md\u0000" (git! s "diff" "--cached" "--name-only" "-z")))
          (is (= "notes1.md\u0000" (git! s "diff" "--name-only" "-z"))))
        (finally
          (delete-tree! (:tmp s)))))))
