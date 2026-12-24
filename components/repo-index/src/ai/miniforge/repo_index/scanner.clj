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
  (:require [ai.miniforge.repo-index.factory :as factory]
            [ai.miniforge.repo-index.scanner-classify :as classify]
            [ai.miniforge.repo-index.scanner-git :as scanner-git]
            [clojure.java.io :as io]))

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

(defn- ^{:stratum 0} compute-language-frequencies
  "Compute language frequency map from non-generated file entries."
  [entries]
  (->> entries
       (remove :generated?)
       (keep :language)
       frequencies))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} enrich-blob-entry
  "Enrich a parsed blob entry with language, line count, and generated? flag."
  [repo-root {:keys [path blob-sha size]}]
  (factory/->file-record path blob-sha size
                         (or (count-lines repo-root path) 0)
                         (classify/detect-language path)
                         (classify/generated-by-path? path)))

;------------------------------------------------------------------------------ Layer 2

;; Public scan
(defn ^{:stratum 2} scan
  "Scan a git repository and build a repo index.

   Arguments:
   - repo-root - Path to the repository root

   Returns:
   - RepoIndex map, or nil if not a git repo / scan fails"
  [repo-root]
  (when-let [tree-sha (scanner-git/tree-sha repo-root)]
    (when-let [blobs (scanner-git/blob-entries repo-root)]
      (let [entries (mapv (partial enrich-blob-entry repo-root) blobs)]
        (factory/->repo-index tree-sha repo-root entries
                              (compute-language-frequencies entries))))))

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
