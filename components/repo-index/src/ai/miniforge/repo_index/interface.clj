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
(ns ai.miniforge.repo-index.interface
  "Public API for the repo-index component.
   API surface class 1 (internal domain boundary): in-process, EDN maps.

   Provides repository scanning, repo map generation, and file retrieval.

   Layer 0: Schema re-exports, index/map/search building, and index lookups
   Layer 1: Single-file retrieval and repo-map text convenience
   Layer 2: Batch file retrieval"
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.repo-index.blob-content :as blob-content]
            [ai.miniforge.repo-index.messages :as messages]
            [ai.miniforge.repo-index.schema :as schema]
            [ai.miniforge.repo-index.factory :as factory]
            [ai.miniforge.repo-index.scanner :as scanner]
            [ai.miniforge.repo-index.scanner-git :as scanner-git]
            [ai.miniforge.repo-index.repo-map :as repo-map]
            [ai.miniforge.repo-index.search-lex :as search-lex]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Messages
(def ^{:stratum 0} t
  "Look up a repo-index message by key, with optional param substitution."
  messages/t)

;; Schema re-exports
(def ^{:stratum 0} FileRecord
  "Malli schema (a [:map ...] vector) for a single file entry in the repo index.
   Keys: :path (non-empty string), :blob-sha (string, min 7), :size (int),
   :lines (int), :language (string or nil), :generated? (boolean)."
  schema/FileRecord)

(def ^{:stratum 0} RepoIndex
  "Malli schema (a [:map ...] vector) for a complete repo index.
   Keys: :tree-sha (string, min 7), :repo-root (non-empty string),
   :files (vector of FileRecord), :file-count (int), :total-lines (int),
   :languages (map of string->int), :indexed-at (inst)."
  schema/RepoIndex)

(def ^{:stratum 0} RepoMapEntry
  "Malli schema (a [:map ...] vector) for a single entry in the repo map.
   Keys: :path (non-empty string), :lang (string or nil), :lines (int),
   :size (int)."
  schema/RepoMapEntry)

(def ^{:stratum 0} RepoMapSlice
  "Malli schema (a [:map ...] vector) for a token-budgeted repo map slice.
   Keys: :tree-sha (string, min 7), :entries (vector of RepoMapEntry),
   :total-files (int), :shown-files (int), :truncated? (boolean),
   :token-estimate (int)."
  schema/RepoMapSlice)

(def ^{:stratum 0} SearchHit
  "Malli schema (a [:map ...] vector) for a single search result.
   Keys: :path (non-empty string), :score (double), :snippets (vector of Snippet)."
  schema/SearchHit)

(def ^{:stratum 0} Snippet
  "Malli schema (a [:map ...] vector) for a search result snippet.
   Keys: :start-line (int), :end-line (int), :text (string)."
  schema/Snippet)

;; Index building
(defn ^{:stratum 0} build-index
  "Build a repo index for a git repository by scanning it.

   No cache: the scan reads each file's line count from this checkout's
   working tree, so an index of the same HEAD tree from another checkout
   (or from before an edit) can be wrong for this one. A cache looked up
   after the scan saved no work either.

   With `{:source :commit}` it reads no working-tree file: line counts and
   `get-file` come from the blobs of HEAD's tree (`scanner/scan-commit`),
   the index records `:source :commit`, and `build-search-index` refuses it.

   Arguments:
   - repo-root - Path to the repository root
   - opts      - Optional map: :source, `:commit` or absent

   Returns:
   - RepoIndex map, or nil if not a git repo"
  ([repo-root] (scanner/scan repo-root))
  ([repo-root {:keys [source]}]
   (if (= :commit source)
     (scanner/scan-commit repo-root)
     (scanner/scan repo-root))))

;; Repo map
(defn ^{:stratum 0} repo-map
  "Generate a token-budgeted repo map from a repo index.

   Arguments:
   - index - RepoIndex map (from build-index)
   - opts  - Optional map:
     - :token-budget       - Max tokens (default 500)
     - :exclude-generated? - Exclude generated files (default true)

   Returns:
   - RepoMapSlice with :text (rendered markdown), :token-estimate, etc."
  ([index] (repo-map/generate index))
  ([index opts] (repo-map/generate index opts)))

;; Lexical search
(defn ^{:stratum 0} build-search-index
  "Build a BM25 search index from a repo index.

   Should be called once after build-index; the result is reusable for
   multiple queries within the same session.

   An index with `:source :commit` gets an `:unsupported` anomaly, subtype
   `:anomalies.repo-index/search-commit-unsupported`, since the search
   index reads files on disk; `anomaly/anomaly?` tells it from a search
   index with no documents.

   Arguments:
   - repo-index - RepoIndex map from build-index

   Returns:
   - SearchIndex map (opaque, pass to search-lex), or that anomaly"
  [repo-index]
  (if (= :commit (:source repo-index))
    (anomaly/sub-anomaly :unsupported :anomalies.repo-index/search-commit-unsupported
                         (messages/t :anomalies.repo-index/search-commit-unsupported)
                         {:repo-index/source :commit})
    (search-lex/build-search-index repo-index)))

(defn ^{:stratum 0} search-lex
  "Search the codebase by keyword using BM25 ranking.

   Arguments:
   - search-index - SearchIndex from build-search-index
   - query        - Search query string
   - opts         - Optional map:
     - :max-results   - Maximum results (default 10)
     - :context-lines - Lines of context around hits (default 3)
     - :max-hits      - Max snippet hits per file (default 5)

   Returns:
   - Vector of SearchHit maps sorted by relevance:
     [{:path :score :snippets [{:start-line :end-line :text}]}]"
  ([search-index query] (search-lex/search search-index query))
  ([search-index query opts] (search-lex/search search-index query opts)))

;; File retrieval
(defn- ^{:stratum 0} find-in-index
  "Find a file record in the index by path. Returns nil if absent."
  [index file-path]
  (first (filter #(= (:path %) file-path) (:files index))))

(defn- ^{:stratum 0} read-file-limited
  "Read a file from disk, truncating to max-lines.
   Returns a file-content map or nil on error."
  [repo-root file-path max-lines]
  (try
    (let [f (io/file repo-root file-path)]
      (when (.isFile f)
        (let [all-lines (str/split-lines (slurp f))
              line-count (count all-lines)
              truncated? (> line-count max-lines)
              kept (if truncated? (take max-lines all-lines) all-lines)]
          (factory/->file-content file-path
                                  (str/join "\n" kept)
                                  (min line-count max-lines)
                                  truncated?))))
    (catch Exception _
      nil)))

(defn- ^{:stratum 0} read-blob-limited
  "`read-file-limited` for RECORD's blob in REPO-ROOT, for an index with
   `:source :commit`: its first MAX-LINES lines (`blob-content/first-lines`),
   which keeps no byte past them. Nil when git cannot read the blob."
  [repo-root {:keys [path blob-sha]} max-lines]
  (when-let [[{:keys [content lines truncated?]}]
             (scanner-git/read-blobs! repo-root [blob-sha] (blob-content/first-lines max-lines))]
    (factory/->file-content path content lines truncated?)))

(defn ^{:stratum 0} find-files
  "Find files in the index matching a predicate."
  [index pred]
  (filterv pred (:files index)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repo-map-text
  "Convenience: generate repo map and return just the rendered text."
  ([index] (:text (repo-map index)))
  ([index opts] (:text (repo-map index opts))))

(defn ^{:stratum 1} get-file
  "Read a single file's contents from disk, using the index for validation.
   An index with `:source :commit` reads the file's blob instead.

   Arguments:
   - index     - RepoIndex map
   - file-path - Relative path to the file
   - opts      - Optional map:
     - :max-lines - Maximum lines to return (default 500)

   Returns:
   - {:path :content :lines :truncated?} or nil if file not in index"
  ([index file-path] (get-file index file-path {}))
  ([index file-path opts]
   (let [max-lines (get opts :max-lines 500)]
     (when-let [record (find-in-index index file-path)]
       (if (= :commit (:source index))
         (read-blob-limited (:repo-root index) record max-lines)
         (read-file-limited (:repo-root index) file-path max-lines))))))

(defn ^{:stratum 1} files-by-language
  "Get all non-generated files for a given language."
  [index language]
  (find-files index
              (fn [f] (and (= (:language f) language) (not (:generated? f))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} get-files
  "Read multiple files from disk, using the index for validation."
  ([index file-paths] (get-files index file-paths {}))
  ([index file-paths opts]
   (->> file-paths
        (map #(get-file index % opts))
        (filterv some?))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def idx (build-index "."))

  (println (repo-map-text idx))
  (get-file idx "deps.edn")
  (get-files idx ["deps.edn" "workspace.edn"])
  (count (files-by-language idx "clojure"))

  :leave-this-here)
