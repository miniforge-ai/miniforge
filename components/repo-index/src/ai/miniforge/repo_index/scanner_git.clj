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
(ns ai.miniforge.repo-index.scanner-git
  "The blob entries of a repository's HEAD tree, from `git ls-tree`, for
   the scanner (`repo-index.scanner`)."
  (:require [ai.miniforge.git-env.interface :as git-env]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} process-env
  "This process's environment, which the scanner's git starts from. A
   function so tests can supply one."
  []
  (System/getenv))

;; Parsing
(defn- ^{:stratum 0} parse-ls-tree-line
  "Parse one NUL-terminated record of `git ls-tree -r -z --long` output.
   Format: <mode> <type> <sha> <size>TAB<path>, the path as stored. Without
   -z git C-quotes an unusual name, `a\"b` as `\"a\\\"b\"`, and the quoted
   string can name another file on disk, such as a link the tree commits.
   Returns nil for non-blob entries."
  [line]
  (when-let [m (re-find #"(?s)^(\d+)\s+(blob)\s+([0-9a-f]+)\s+(\d+)\t(.+)\z" line)]
    (let [[_ _mode _type blob-sha size-str path] m]
      {:path path
       :blob-sha blob-sha
       :size (parse-long size-str)})))

;------------------------------------------------------------------------------ Layer 1

;; Git commands
(defn- ^{:stratum 1} run-git-command
  "Execute git with ARGS in repo-root and return trimmed stdout, or nil on
   failure.

   git starts from `process-env` without `git-env/repository-env-vars`
   (GIT_DIR, GIT_COMMON_DIR, GIT_REPLACE_REF_BASE and the rest), so it
   reads repo-root, not a repository an inherited variable names, as a
   git hook's environment does. `--no-replace-objects` comes before ARGS:
   git then reads the commits and trees the ids name, not the
   replacements a refs/replace ref gives them."
  [repo-root args]
  (try
    (let [pb  (ProcessBuilder. ^java.util.List (into ["git" "--no-replace-objects"] args))
          _   (.directory pb (io/file repo-root))
          _   (doto (.environment pb)
                (.clear)
                (.putAll (git-env/without-repository-env (process-env))))
          proc (.start pb)
          output (slurp (.getInputStream proc))
          exit-code (.waitFor proc)]
      (when (zero? exit-code)
        (str/trim output)))
    (catch Exception _
      nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} blob-entries
  "The blob entries of TREE in repo-root, each {:path :blob-sha :size}
   (`git ls-tree -r -z --long TREE`), or nil when git fails. The scan
   passes the id `tree-sha` read, so the files it lists come from the
   tree it records, even when HEAD moves between the two commands."
  [repo-root tree]
  (when-let [output (run-git-command repo-root ["ls-tree" "-r" "-z" "--long" tree])]
    (keep parse-ls-tree-line (str/split output #"\u0000"))))

(defn ^{:stratum 2} tree-sha
  "Get the tree SHA for HEAD."
  [repo-root]
  (run-git-command repo-root ["rev-parse" "HEAD^{tree}"]))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (take 5 (blob-entries "." (tree-sha ".")))
  (tree-sha ".")
  :leave-this-here)
