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
(ns ai.miniforge.repo-index.scanner
  "Walk git tree via `git ls-tree` to build a repo index.

   HEAD's blobs come from `repo-index.scanner-git`; language detection and
   generated-file patterns, config-driven, from `repo-index.scanner-classify`."
  (:require [ai.miniforge.repo-index.blob-content :as blob-content]
            [ai.miniforge.repo-index.factory :as factory]
            [ai.miniforge.repo-index.scanner-classify :as classify]
            [ai.miniforge.repo-index.scanner-git :as scanner-git]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} count-lines
  "Count lines in a file. Returns 0 for binary/unreadable files."
  [repo-root path]
  (try
    (let [f (io/file repo-root path)]
      (when (.isFile f)
        (with-open [rdr (io/reader f)]
          (count (line-seq rdr)))))
    (catch Exception _
      0)))

(defn- ^{:stratum 0} skip-reason
  "Why the scan leaves `path` under `repo-root` out of the index, or nil.
   `:symlink` when the path, or a directory on the way to it, is a symbolic
   link on disk; `:outside-tree` when a segment is empty, `.` or `..`.
   Every index read (`count-lines`, `get-file`, the search index) opens the
   path on disk, and a PR's checkout, a fork's included, decides what is
   there: a committed link, a committed directory that a link replaced (a
   case-insensitive checkout of `B/x` beside a link `b` does this), or a
   link whose name is another entry's C-quoted name."
  [repo-root path]
  (let [segments (str/split path #"/" -1)]
    (if (some #{"" "." ".."} segments)
      :outside-tree
      (loop [p (.toPath (io/file repo-root)) [segment & more] segments]
        (when segment
          (let [p (.resolve p ^String segment)]
            (if (Files/isSymbolicLink p) :symlink (recur p more))))))))

(defn- ^{:stratum 0} commit-skip-reason
  "Why the commit source leaves ENTRY (`scanner-git/tree-entries`) out of
   the index, or nil, from the tree alone: `:outside-tree` as `skip-reason`
   gives it, `:submodule` for a submodule's commit, which has no blob, and
   `:symlink` for a link (mode 120000), whose blob names its target."
  [{:keys [path type mode]}]
  (cond
    (some #{"" "." ".."} (str/split path #"/" -1)) :outside-tree
    (= "commit" type)                               :submodule
    (= "120000" mode)                               :symlink))

(defn- ^{:stratum 0} compute-language-frequencies
  "Compute language frequency map from non-generated file entries."
  [entries]
  (->> entries
       (remove :generated?)
       (keep :language)
       frequencies))

(defn- ^{:stratum 0} file-record
  "The file record of a parsed blob entry with LINES lines."
  [{:keys [path blob-sha size]} lines]
  (factory/->file-record path blob-sha size lines
                         (classify/detect-language path)
                         (classify/generated-by-path? path)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} enrich-blob-entry
  "Enrich a parsed blob entry with language, line count, and generated? flag."
  [repo-root {:keys [path] :as entry}]
  (file-record entry (or (count-lines repo-root path) 0)))

(defn ^{:stratum 1} scan-commit
  "`scan` from HEAD's blobs in REPO-ROOT, not the working tree, with
   `blob-content/line-count` and git run with `scanner-git/no-fetch-env`.
   `commit-skip-reason` gives :files-skipped. Nil when any git fails or any
   blob is missing."
  [repo-root]
  (when-let [tree-sha (scanner-git/tree-sha repo-root scanner-git/no-fetch-env)]
    (when-let [entries (scanner-git/tree-entries repo-root tree-sha scanner-git/no-fetch-env)]
      (let [skipped (into [] (keep #(some->> (commit-skip-reason %) (hash-map :path (:path %) :reason)))
                          entries)
            skip?   (into #{} (map :path) skipped)
            kept    (into [] (remove (comp skip? :path)) entries)]
        (when-let [counts (scanner-git/read-blobs! repo-root (map :blob-sha kept) blob-content/line-count)]
          (let [records (mapv file-record kept counts)]
            (assoc (factory/->repo-index tree-sha repo-root records (compute-language-frequencies records))
                   :files-skipped skipped
                   :source :commit)))))))

;------------------------------------------------------------------------------ Layer 2

;; Public scan
(defn ^{:stratum 2} scan
  "Scan a git repository and build a repo index.

   Arguments:
   - repo-root - Path to the repository root

   Returns:
   - RepoIndex map, or nil if not a git repo / scan fails. A path that a
     link on disk would redirect (`skip-reason`) is not in `:files`;
     `:files-skipped` lists each as {:path :reason}."
  [repo-root]
  (when-let [tree-sha (scanner-git/tree-sha repo-root)]
    (when-let [blobs (scanner-git/blob-entries repo-root tree-sha)]
      (let [skipped (into [] (keep (fn [{:keys [path]}]
                                     (when-let [reason (skip-reason repo-root path)]
                                       {:path path :reason reason})))
                          blobs)
            skip?   (into #{} (map :path) skipped)
            entries (into [] (comp (remove (comp skip? :path))
                                   (map (partial enrich-blob-entry repo-root)))
                          blobs)]
        (assoc (factory/->repo-index tree-sha repo-root entries
                                     (compute-language-frequencies entries))
               :files-skipped skipped)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def idx (scan "."))

  (:tree-sha idx)
  (:file-count idx)
  (:total-lines idx)
  (:languages idx)

  (take 5 (:files idx))
  (filter :generated? (:files idx))

  :leave-this-here)
