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
(ns ai.miniforge.phase.file-context
  "Load existing file contents for agent context.

   Layer 0 utility that reads files from disk with safety limits,
   providing agents visibility into existing implementations. The limits
   come from `file-context-config/limits`."
  (:require [ai.miniforge.phase.file-context-config :as file-context-config]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.nio.file LinkOption)))

;------------------------------------------------------------------------------ Layer 0

;; File reading
(defn ^{:stratum 0} file-within-root
  "The file at relative `path` under `worktree-path`, at its real path, or
   nil when it is missing, when `path` is absolute, or when its real path,
   with `..` segments and symlinks resolved, is outside the worktree's real
   path. An empty path or `.` gives the worktree itself, which
   `read-file-limited` refuses as a directory. A symlink in a checked-out
   tree can point at any file on this host: `mf pr respond` checks out any PR, a fork's included, and reading
   through such a link would put that file in an agent's prompt."
  [worktree-path path]
  (try
    (let [follow-links (make-array LinkOption 0)
          root (.toRealPath (.toPath (io/file worktree-path)) follow-links)
          real (.toRealPath (.toPath (io/file worktree-path path)) follow-links)]
      (when (.startsWith real root)
        (.toFile real)))
    (catch java.io.IOException _ nil)
    ;; io/file refuses an absolute second path.
    (catch IllegalArgumentException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-file-limited
  "Read a single file, truncating to max-lines.

   Arguments:
   - worktree-path - Root directory of the worktree
   - path - Relative file path
   - max-lines - Maximum number of lines to include

   Returns:
   - {:path :content :truncated? :lines} or nil for non-existent/directory paths,
     and for a path whose real path is outside the worktree (`file-within-root`)"
  [worktree-path path max-lines]
  (try
    (when-let [f (file-within-root worktree-path path)]
      (when (.isFile f)
        (let [all-lines (str/split-lines (slurp f))
              line-count (count all-lines)
              truncated? (> line-count max-lines)
              kept-lines (if truncated?
                           (take max-lines all-lines)
                           all-lines)]
          {:path path
           :content (str/join "\n" kept-lines)
           :truncated? truncated?
           :lines (min line-count max-lines)})))
    (catch Exception _
      nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-files-in-scope
  "Load existing file contents for files in scope.

   Arguments:
   - worktree-path - Root directory of the worktree
   - files-in-scope - Seq of relative file paths
   - opts - Optional map with :max-files and :max-lines-per-file overrides

   Returns:
   - Vector of file maps {:path :content :truncated? :lines},
     capped at max-files. Nil entries are removed."
  ([worktree-path files-in-scope]
   (load-files-in-scope worktree-path files-in-scope {}))
  ([worktree-path files-in-scope opts]
   (let [{:keys [max-files max-lines-per-file]} (merge file-context-config/limits opts)]
     (when (seq files-in-scope)
       (->> files-in-scope
            (take max-files)
            (map #(read-file-limited worktree-path % max-lines-per-file))
            (filterv some?))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Load files from the current directory
  (load-files-in-scope "." ["deps.edn" "README.md"])

  ;; Read a single file with limit
  (read-file-limited "." "deps.edn" 50)

  :leave-this-here)
