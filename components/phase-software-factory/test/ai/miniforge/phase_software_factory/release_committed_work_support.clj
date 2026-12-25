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
(ns ai.miniforge.phase-software-factory.release-committed-work-support
  "The git fixtures `release-committed-work-test` and
   `release-checking-commits-test` use: a git run with a fixed identity, a
   commit of one file, and a task branch whose commit sits past its base.
   Split out of `release-committed-work-test` (rule 210 layer budget); the
   definitions moved unchanged."
  (:require
   [clojure.test :refer [is]]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git!
  "Run git in `dir` with a fixed identity; return trimmed stdout."
  [dir & args]
  (let [{:keys [exit out err]}
        (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.invalid"
               "-c" "commit.gpgsign=false" "-c" "protocol.file.allow=always"
               (concat args [:dir dir]))]
    (is (zero? exit) (str "git " (str/join " " args) ": " err))
    (str/trim out)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} commit-file!
  "Write `path` under `dir` and commit it; return the new HEAD."
  [dir path content]
  (let [file (io/file dir path)]
    (io/make-parents file)
    (spit file content)
    (git! dir "add" "--" path)
    (git! dir "commit" "-q" "-m" (str "add " path))
    (git! dir "rev-parse" "HEAD")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-task-branch
  "Call `f` with a repo whose base commit holds README.md and whose task
   commit adds `path`, and with the two commits' shas. The worktree is
   clean."
  [path f]
  (let [dir (str (fs/create-temp-dir {:prefix "release-committed-"}))]
    (try
      (git! dir "init" "-q")
      (let [base (commit-file! dir "README.md" "# base\n")
            head (commit-file! dir path "(ns feature)\n")]
        (is (= "" (git! dir "status" "--porcelain")) "fixture: worktree is clean")
        (f dir base head))
      (finally
        (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
