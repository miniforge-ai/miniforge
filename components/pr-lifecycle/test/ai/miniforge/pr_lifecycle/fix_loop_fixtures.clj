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
  "Git and a temp miniforge home for the fix-loop tests that set up real
   repositories."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git!
  "Trimmed stdout of `git args` in `dir`, without the repository
   variables a git hook exports, with hooks and signing off."
  [dir & args]
  (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                              "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
                              "-c" "user.email=t@example.com" "-c" "user.name=t" args)))))

(defn ^{:stratum 0} with-temp-home
  "clojure.test fixture: the miniforge home is a fresh temp dir during
   the test, so the state the fix loop keeps (approved configurations,
   quarantines) is never written under the real one."
  [f]
  (let [home (str (fs/create-temp-dir {:prefix "fix-loop-home-"}))]
    (try
      (with-redefs [mf-config/miniforge-home (constantly home)]
        (f))
      (finally (fs/delete-tree home)))))
