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
(ns changed-tests
  "`bb test`: the tests of the projects changed since the stable tag, then
   the development tests when a file they cover changed."
  (:require
   [ai.miniforge.bb-test-runner.interface :as bb-test-runner]
   [babashka.process :as p]
   [clojure.string :as str]
   [task-messages :as msg]
   [test-runner]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git
  "What git prints for `args` in `dir`. Nil, after printing git's error,
   when it fails."
  [dir & args]
  (let [env (bb-test-runner/sanitize-git-worktree-env (into {} (System/getenv)))
        {:keys [exit out err]} (apply p/sh {:dir dir :env env} "git" args)]
    (if (zero? exit)
      out
      (binding [*out* *err*] (println err)))))

(defn ^{:stratum 0} exit!
  "End the process with `code`."
  [code]
  (System/exit code))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} changed-paths
  "The files of the repository at `dir` that differ from the stable tag
   Polylith compares with, the first one in `git log`: committed, staged,
   unstaged and untracked. A renamed file counts under both names. Nil when
   there is no such tag or git fails."
  [dir]
  (let [stable (map #(str "--decorate-refs=refs/tags/" %) (bb-test-runner/stable-tag-globs))
        log (apply git dir "log" "--format=%H %D" stable)
        tagged (some->> log (re-find #"(?m)^(\p{XDigit}+) \S") second)
        tracked (when tagged (git dir "diff" "--name-only" "-z" "--no-renames" tagged "--"))
        untracked (when tracked (git dir "ls-files" "-z" "--others" "--exclude-standard"))]
    (when untracked
      (remove str/blank? (str/split (str tracked untracked) #"\u0000")))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-changed!
  "Run the tests of the projects changed since the stable tag, then the
   development tests, whether the first passed or not. Skip the second when
   no file they cover changed; when that is unknown, run them. Exits
   non-zero when either fails: `test-runner/development` does so itself."
  []
  (let [changed (changed-paths ".")
        exit (test-runner/run-stream! "bb" "scripts/test-since-stable.bb")]
    (if (or (nil? changed) (bb-test-runner/dev-tests-needed? changed))
      (test-runner/development)
      (println (msg/t :changed-tests/development-skipped)))
    (when-not (zero? exit)
      (exit! exit))))

(comment
  (changed-paths "."))
