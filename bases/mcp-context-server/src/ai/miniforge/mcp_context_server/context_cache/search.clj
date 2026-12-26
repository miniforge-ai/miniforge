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
  "Grep and glob over the context cache, with shell fallbacks. Glob
   returns the cached paths that match plus any further matches a walk of
   source-root finds. Grep searches the cached files and runs ripgrep only
   when they hold no match, caching the files ripgrep finds. Both record
   misses for what the cache lacked."
  (:require [ai.miniforge.mcp-context-server.context-cache.read-write :as read-write]
            [ai.miniforge.mcp-context-server.context-cache.state :as state]
            [ai.miniforge.mcp-context-server.context-cache.text :as text]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Grep helpers: file selection and fallback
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
  "Fall back to ripgrep for files not in cache. The pattern goes in after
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

(defn- ^{:stratum 0} superseded?
  "True when the cache holds the file of ripgrep's result with other text on
   that line: a change made in the worktree, which source-root lacks."
  [{:keys [path line-number text]}]
  (let [key     (read-write/cached-key path)
        content (when-not (read-write/cache-stale? key) (state/cache-get key))]
    (and content (not= text (nth (str/split-lines content) (dec line-number) nil)))))

(defn- ^{:stratum 0} cache-new-files!
  "Cache files discovered by shell grep that aren't already cached.
   Records a miss for each newly cached file."
  [results pattern-str]
  (doseq [path (distinct (map :path results))
          :let [key (state/source-key path)]
          :when (nil? (state/cache-get key))]
    (try
      (let [content (slurp (state/resolve-source-path path))]
        (read-write/cache-put! key content)
        (state/record-miss! "context_grep" {:path path :pattern pattern-str}
                      (text/estimate-tokens content)))
      (catch Exception _ nil))))

;------------------------------------------------------------------------------ Layer 1

;; Glob helpers
(defn ^{:stratum 1} glob-with-union
  "Match cached paths, union with filesystem glob, record misses for
   files found only on disk. Returns a sequence of matched paths."
  [pattern]
  (let [files         (read-write/named-files)
        cache-matches (sort (filter #(text/glob-matches? pattern %) (keys files)))
        fs-matches    (or (shell-glob pattern) [])
        cache-set     (set cache-matches)
        new-from-fs   (remove cache-set fs-matches)]
    (when (seq new-from-fs)
      (state/record-miss! "context_glob"
                    {:pattern pattern :fs-only-count (count new-from-fs)}
                    0))
    (concat cache-matches new-from-fs)))

(defn ^{:stratum 1} grep-with-fallback
  "Search cached files first. On cache miss, fall back to ripgrep,
   cache any newly discovered files, and record misses. Lines the cache holds
   other text for (`superseded?`) are left out. Results name a file
   as `target-path` does, or by the name `glob-filter` matched."
  [pattern-str target-path glob-filter]
  (let [target-key    (some-> target-path read-write/cached-key)
        files         (cond
                        target-key  (when-let [content (state/cache-get target-key)]
                                      {target-path content})
                        glob-filter (read-write/named-files)
                        :else       (state/cached-files))
        searchable    (filter-cached-files files target-path glob-filter)
        cache-results (search-cached-files searchable pattern-str)]
    (when target-key (read-write/record-names! target-path))
    (cond
      (and target-path (nil? target-key))
      []

      (seq cache-results)
      cache-results

      :else
      (let [rg-results (vec (remove superseded? (shell-grep pattern-str target-path glob-filter)))]
        (if (seq rg-results)
          (do (run! read-write/record-names! (distinct (map :path rg-results)))
              (cache-new-files! rg-results pattern-str)
              rg-results)
          (do (state/record-miss! "context_grep"
                            {:pattern pattern-str :path target-path
                             :glob glob-filter :hit false}
                            0)
              []))))))
