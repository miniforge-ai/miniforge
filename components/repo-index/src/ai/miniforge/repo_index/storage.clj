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
(ns ai.miniforge.repo-index.storage
  "Persist and load repo indexes at
   `<git-common-dir>/miniforge/index/<tree-sha>.edn`. Git never tracks
   files there, so the cache never looks like agent work in a worktree,
   and worktrees of one repository share it. Filesystem I/O only: the git
   directory is read from `<repo-root>/.git`, with no git subprocess."
  (:require [clojure.java.io :as io]
            [clojure.edn :as edn]
            [clojure.string :as str])
  (:import [java.nio.file Files StandardCopyOption]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private index-subdir
  "Path under the git common directory that holds the index cache."
  ["miniforge" "index"])

(def ^{:stratum 0} ^:private max-cached-indexes
  "How many indexes the cache keeps; a save deletes the oldest beyond
   this. One index is a few hundred KB, and every task worktree of the
   repository writes to this one cache, so without a bound it grows by
   one file per indexed tree for ever. Twenty covers the trees a run
   and its retries revisit."
  20)

(defn- ^{:stratum 0} temp-file
  "Return a sibling temp path for an atomic write; stays on the same
   filesystem as target so the rename that follows is atomic."
  ^java.io.File [^java.io.File target]
  (io/file (.getParentFile target)
           (str (.getName target) "." (random-uuid) ".tmp")))

(defn ^{:stratum 0} git-common-dir
  "The git common directory for the repository rooted at `repo-root`, or
   nil when `repo-root` has no `.git` entry.

   - `.git` is a directory: that directory.
   - `.git` is a file (a linked worktree or a submodule): it reads
     `gitdir: <path>`, relative to `repo-root` when not absolute. A linked
     worktree's gitdir holds a `commondir` file naming the common
     directory, relative to the gitdir; without one the gitdir is the
     common directory."
  [repo-root]
  (let [dot-git (io/file repo-root ".git")]
    (cond
      (.isDirectory dot-git)
      dot-git

      (.isFile dot-git)
      (when-let [gitdir-path (some->> (slurp dot-git)
                                      (re-find #"(?m)^gitdir:\s*(.+?)\s*$")
                                      second)]
        (let [gitdir (let [f (io/file gitdir-path)]
                       (if (.isAbsolute f) f (io/file repo-root gitdir-path)))
              commondir (io/file gitdir "commondir")]
          (.getCanonicalFile
           (if (.isFile commondir)
             (let [common-path (str/trim (slurp commondir))
                   f (io/file common-path)]
               (if (.isAbsolute f) f (io/file gitdir common-path)))
             gitdir))))

      :else
      nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} index-file
  "The cache file for `tree-sha`, or nil outside a git repository."
  [repo-root tree-sha]
  (when-let [common-dir (git-common-dir repo-root)]
    (apply io/file common-dir (conj index-subdir (str tree-sha ".edn")))))

(defn- ^{:stratum 1} prune-cache!
  "Delete all but the `max-cached-indexes` most recently written cache
   files in `dir`."
  [^java.io.File dir]
  (->> (.listFiles dir)
       (filter #(str/ends-with? (.getName ^java.io.File %) ".edn"))
       (sort-by #(.lastModified ^java.io.File %) >)
       (drop max-cached-indexes)
       (run! #(io/delete-file % true))))

;------------------------------------------------------------------------------ Layer 2

;; Persistence
(defn ^{:stratum 2} save-index
  "Save a repo index to the cache, keyed by tree-sha.

   Arguments:
   - repo-root - Path to the repository root
   - index     - RepoIndex map from scanner/scan

   Keeps the newest `max-cached-indexes` cache files and deletes the rest.

   Returns:
   - Path to the saved file, or nil on failure or outside a git repository"
  [repo-root index]
  (try
    (when-let [f (index-file repo-root (:tree-sha index))]
      (.mkdirs (.getParentFile f))
      (let [tmp (temp-file f)]
        (try
          (spit tmp (pr-str index))
          (Files/move (.toPath tmp) (.toPath f)
                      (into-array java.nio.file.CopyOption
                                  [StandardCopyOption/ATOMIC_MOVE
                                   StandardCopyOption/REPLACE_EXISTING]))
          (finally
            ;; Gone after a successful move; on failure, don't leave a
            ;; uniquely named orphan behind for every attempt.
            (Files/deleteIfExists (.toPath tmp)))))
      (prune-cache! (.getParentFile f))
      (.getPath f))
    (catch Exception _
      nil)))

(defn ^{:stratum 2} load-index
  "Load a previously saved repo index by tree-sha.

   Arguments:
   - repo-root - Path to the repository root
   - tree-sha  - Git tree SHA to look up

   Returns:
   - RepoIndex map, or nil if not found or outside a git repository"
  [repo-root tree-sha]
  (try
    (when-let [f (index-file repo-root tree-sha)]
      (when (.exists f)
        (edn/read-string (slurp f))))
    (catch Exception _
      nil)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[ai.miniforge.repo-index.scanner :as scanner])
  (def idx (scanner/scan "."))

  ;; Save
  (save-index "." idx)

  ;; Load
  (load-index "." (:tree-sha idx))

  :leave-this-here)
