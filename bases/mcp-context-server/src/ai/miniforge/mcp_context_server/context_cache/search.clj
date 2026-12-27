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
(ns ai.miniforge.mcp-context-server.context-cache.search
  "Grep and glob over the context cache and source-root. Glob returns the
   cached paths that match plus any further matches a walk of source-root
   finds. Grep searches the cached files, and with ripgrep the files the
   cache does not hold, caching the files whose matches it returns. Both
   record misses for what the cache lacked."
  (:require [ai.miniforge.mcp-context-server.context-cache.read-write :as read-write]
            [ai.miniforge.mcp-context-server.context-cache.state :as state]
            [ai.miniforge.mcp-context-server.context-cache.text :as text]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-grep-results
  "Most matching lines one context_grep call returns. A search of the whole
   source-root can match thousands of lines, more than an agent can read;
   past this many, the response says how many there were."
  250)

;; Grep helpers: file selection and ripgrep
(defn ^{:stratum 0} filter-cached-files
  "Select which cached files to search based on path or glob filter.
   Returns a {path → content} map."
  [files target-path glob-filter]
  (cond
    target-path  (select-keys files [target-path])
    glob-filter  (into {} (filter (fn [[p _]] (text/glob-matches? glob-filter p))) files)
    :else        files))

(defn- ^{:stratum 0} search-cached-files
  "Grep across a map of {path → content} for a pattern.
   Returns a flat vector of grep result maps."
  [files-map pattern-str]
  (into [] (mapcat (fn [[path content]] (text/grep-file path content pattern-str))) files-map))

(defn ^{:stratum 0} shell-grep
  "Search source-root with ripgrep. The pattern goes in after
   `-e` and the path after `--`, so neither is ever read as an rg flag
   (`--pre=<cmd>` would run a program on every file); a path outside
   source-root is refused. With no path, `.` is passed explicitly: rg
   given no path searches stdin when it is a pipe, which it is under
   shell/sh. `-H` prints the file's name for a search of one file, which rg
   otherwise leaves out. Returns vector of {:path :line-number :text} or nil."
  [pattern-str target-path glob-filter]
  (try
    (when (or (nil? target-path) (state/confined-path (state/source-root) target-path))
      (let [args (cond-> ["rg" "--no-heading" "-H" "-n" "-e" pattern-str]
                   glob-filter (into ["--glob" glob-filter])
                   true        (conj "--" (or target-path ".")))
            {:keys [out]} (apply shell/sh (concat args [:dir (state/source-root)]))]
      (when-not (str/blank? out)
        (->> (str/split-lines out)
             (map (fn [line]
                    (let [[file-part & rest-parts] (str/split line #":" 3)]
                      (when (>= (count rest-parts) 1)
                        {:path (str/replace-first file-part #"^\./" "")
                         :line-number (try (Integer/parseInt (first rest-parts))
                                           (catch Exception _ 0))
                         :text (str/join ":" (rest rest-parts))}))))
             (filter some?)
             vec))))
    (catch Exception _e nil)))

(defn ^{:stratum 0} shell-glob
  "Fall back to filesystem glob by walking source-root.
   Returns vector of relative file paths or nil."
  [pattern]
  (try
    (let [root (io/file (state/source-root))
          root-path (.toPath (.getAbsoluteFile root))
          matches (->> (tree-seq (fn [^java.io.File file]
                                   (and (.isDirectory file)
                                        (not= ".git" (.getName file))))
                                 #(.listFiles ^java.io.File %)
                                 root)
                       rest
                       (filter #(.isFile ^java.io.File %))
                       (map (fn [^java.io.File file]
                              (-> root-path
                                  (.relativize (.toPath (.getAbsoluteFile file)))
                                  str)))
                       (filter #(text/glob-matches? pattern %))
                       sort
                       vec)]
      (when (seq matches)
        matches))
    (catch Exception _e nil)))

(defn- ^{:stratum 0} uncached-results
  "The ripgrep results from files the cache does not hold: a cached file is
   searched in the cache. Paths are compared after resolving them against
   source-root and the file system, so a file cached under its absolute
   path, or reached through a link, still counts as cached."
  [rg-results files]
  (let [canonical (memoize #(some-> (state/resolve-source-path %)
                                    io/file
                                    .getCanonicalPath))
        cached    (into #{} (keep canonical) (keys files))]
    (remove #(contains? cached (canonical (:path %))) rg-results)))

(defn- ^{:stratum 0} cache-new-files!
  "Cache files discovered by shell grep that aren't already cached.
   Records a miss for each newly cached file."
  [results pattern-str known-files]
  (doseq [path (distinct (map :path results))
          :when (not (contains? known-files path))]
    (try
      (let [content (slurp (state/resolve-source-path path))]
        (read-write/cache-put! path content)
        (state/record-miss! "context_grep" {:path path :pattern pattern-str}
                      (text/estimate-tokens content)))
      (catch Exception _ nil))))

;------------------------------------------------------------------------------ Layer 1

;; Glob helpers
(defn ^{:stratum 1} glob-with-union
  "Match cached paths, union with filesystem glob, record misses for
   files found only on disk. Returns a sequence of matched paths."
  [pattern]
  (let [files         (state/cached-files)
        cache-matches (sort (filter #(text/glob-matches? pattern %) (keys files)))
        fs-matches    (or (shell-glob pattern) [])
        cache-set     (set cache-matches)
        new-from-fs   (remove cache-set fs-matches)]
    (when (seq new-from-fs)
      (state/record-miss! "context_glob"
                    {:pattern pattern :fs-only-count (count new-from-fs)}
                    0))
    (concat cache-matches new-from-fs)))

(defn ^{:stratum 1} grep-with-union
  "Search the cached files and, with ripgrep, the files the cache does not
   hold, so a match in a file nothing has read yet is found too. ripgrep
   skips hidden and git-ignored files. Returns {:matches :total}: at most
   `max-grep-results` matches, the cached files' first and then the others
   by path and line, and how many there were. Caches each file a returned
   match comes from that the cache did not hold, recording a miss for it;
   with no match, records one miss. A path outside source-root finds
   nothing."
  [pattern-str target-path glob-filter]
  (if (and target-path (nil? (state/resolve-source-path target-path)))
    {:matches [] :total 0}
    (let [files   (state/cached-files)
          cached  (search-cached-files
                   (filter-cached-files files target-path glob-filter)
                   pattern-str)
          found   (sort-by (juxt :path :line-number)
                           (uncached-results
                            (or (shell-grep pattern-str target-path glob-filter) [])
                            files))
          all     (into cached found)
          matches (vec (take max-grep-results all))]
      (cache-new-files! matches pattern-str files)
      (when (empty? all)
        (state/record-miss! "context_grep"
                            {:pattern pattern-str :path target-path
                             :glob glob-filter :hit false}
                            0))
      {:matches matches :total (count all)})))
