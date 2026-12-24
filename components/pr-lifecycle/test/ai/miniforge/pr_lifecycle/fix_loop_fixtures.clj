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
(ns ai.miniforge.pr-lifecycle.fix-loop-fixtures
  "Git, and a checkout with a bare origin, for the fix-loop tests that
   set up real repositories."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git!
  "Trimmed stdout of `git args` in `dir`, without the repository
   variables a git hook exports, with hooks and signing off."
  [dir & args]
  (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                              "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
                              "-c" "user.email=t@example.com" "-c" "user.name=t" args)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checkout!
  "A temp dir holding a checkout of branch fix/x, with README committed,
   and a bare origin it is pushed to. Returns {:base :dir}."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-loop-"}))
        dir (str (fs/path base "work"))
        remote (str (fs/path base "origin.git"))]
    (git! base "init" "-q" "--bare" remote)
    (git! base "init" "-q" "-b" "fix/x" dir)
    (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                   "commit.gpgsign" "false" "core.excludesFile" "/dev/null"}]
      (git! dir "config" k v))
    (spit (io/file dir "README") "base\n")
    (git! dir "add" "README")
    (git! dir "commit" "-q" "-m" "base")
    (git! dir "remote" "add" "origin" remote)
    (git! dir "push" "-q" "origin" "fix/x")
    {:base base :dir dir}))
