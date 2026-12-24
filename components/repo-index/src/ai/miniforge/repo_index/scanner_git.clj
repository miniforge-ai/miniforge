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
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Git commands
(defn- ^{:stratum 0} run-git-command
  "Execute a git command in repo-root and return trimmed stdout, or nil on failure.

   Clears git environment overrides (GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE)
   so the command operates on repo-root rather than any inherited worktree context."
  [repo-root args]
  (try
    (let [pb  (ProcessBuilder. ^java.util.List args)
          _   (.directory pb (io/file repo-root))
          env (.environment pb)
          _   (doto env
                (.remove "GIT_DIR")
                (.remove "GIT_WORK_TREE")
                (.remove "GIT_INDEX_FILE"))
          proc (.start pb)
          output (slurp (.getInputStream proc))
          exit-code (.waitFor proc)]
      (when (zero? exit-code)
        (str/trim output)))
    (catch Exception _
      nil)))

;; Parsing
(def ^{:stratum 0} ^:private symlink-mode
  "The `git ls-tree` mode of a symbolic link. A link's target can be any
   file on this host, and the checkout may be any PR's tree, a fork's
   included, so the index leaves links out: no index read follows one."
  "120000")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} parse-ls-tree-line
  "Parse a single line of `git ls-tree -r --long` output.
   Format: <mode> <type> <sha> <size> <path>
   Returns nil for non-blob entries and for symbolic links (`symlink-mode`)."
  [line]
  (when-let [m (re-find #"^(\d+)\s+(blob)\s+([0-9a-f]+)\s+(\d+)\s+(.+)$" line)]
    (let [[_ mode _type blob-sha size-str path] m]
      (when (not= symlink-mode mode)
        {:path path
         :blob-sha blob-sha
         :size (parse-long size-str)}))))

(defn ^{:stratum 1} tree-sha
  "Get the tree SHA for HEAD."
  [repo-root]
  (run-git-command repo-root ["git" "rev-parse" "HEAD^{tree}"]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} blob-entries
  "The blob entries of HEAD's tree in repo-root, each {:path :blob-sha
   :size} (`git ls-tree -r --long HEAD`), or nil when git fails."
  [repo-root]
  (when-let [output (run-git-command repo-root ["git" "ls-tree" "-r" "--long" "HEAD"])]
    (keep parse-ls-tree-line (str/split-lines output))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (take 5 (blob-entries "."))
  (tree-sha ".")
  :leave-this-here)
