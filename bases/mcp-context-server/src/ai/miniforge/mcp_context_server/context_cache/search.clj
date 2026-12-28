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
   cache does not hold or holds out of date, caching the files new to it
   whose matches it returns. Both record misses for what the cache lacked."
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
(defn- ^{:stratum 0} canonical-path
  "`path` resolved against source-root and the file system, or nil when it
   lands outside source-root. A file's relative and absolute spellings, and
   a link to it, give the same canonical path."
  [path]
  (some-> (state/resolve-source-path path) io/file .getCanonicalPath))

(defn- ^{:stratum 0} within?
  "Whether the absolute path `path` is `target`, or lies beneath it."
  [target path]
  (boolean (and target path
                (or (= path target)
                    (str/starts-with? path (str target java.io.File/separator))))))

(defn- ^{:stratum 0} preferred-entry
  "Of `entries`, names of one cached file, the one to search it under: the
   entry named `target-path` when there is one, else the shortest name."
  [target-path entries]
  (or (first (filter #(= target-path (key %)) entries))
      (first (sort-by (juxt (comp count key) key) entries))))

(defn- ^{:stratum 0} cache-searchable?
  "Whether the cached files can be searched for `pattern-str` with Java's
   regex engine and find what ripgrep would. It must be a string Java
   compiles: ripgrep reads some patterns Java rejects, such as
   `(?P<name>...)`, and compiling is the only way Java offers to tell. It
   must hold no POSIX class such as `[:digit:]`, which ripgrep reads inside
   a bracket and Java reads as the characters it is spelled with. It must
   not turn on case-insensitive matching, as `(?i)` and `(?mi:...)` do:
   Java folds `İ` and `ı` to `i`, and ripgrep folds neither."
  [pattern-str]
  (and (string? pattern-str)
       (not (re-find #"\[:\^?[a-z]+:\]" pattern-str))
       (not (re-find #"\(\?[a-zA-Z]*i" pattern-str))
       (try
         (some? (text/compile-pattern pattern-str))
         (catch java.util.regex.PatternSyntaxException _e false))))

(defn- ^{:stratum 0} search-cached-files
  "Grep across a map of {path → content} for a pattern.
   Returns a flat vector of grep result maps."
  [files-map pattern-str]
  (into [] (mapcat (fn [[path content]] (text/grep-file path content pattern-str))) files-map))

(defn- ^{:stratum 0} rg-match
  "One line of `rg --null -n` output as {:path :line-number :text}: the
   name ends at the NUL byte, and the line number and text are split at
   the next colon. Nil for a line without a line number, such as rg's
   note that a file it was given is binary."
  [line]
  (let [[file-part numbered] (str/split line #"\x00" 2)
        [number text]        (some-> numbered (str/split #":" 2))
        line-number          (some-> number parse-long)
        path                 (str/replace-first file-part #"^\./" "")]
    (when (and line-number text)
      {:path path :line-number line-number :text text})))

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

(defn- ^{:stratum 0} cache-new-files!
  "Cache each file a result comes from, recording a miss for it. The caller
   passes only results from files the cache does not hold."
  [results pattern-str]
  (doseq [path (distinct (map :path results))]
    (try
      (let [content (slurp (state/resolve-source-path path))]
        (read-write/cache-put! path content)
        (state/record-miss! "context_grep" {:path path :pattern pattern-str}
                      (text/estimate-tokens content)))
      (catch Exception _ nil))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} shell-grep
  "Search source-root with ripgrep. The pattern goes in after
   `-e` and the path after `--`, so neither is ever read as an rg flag
   (`--pre=<cmd>` would run a program on every file); a path outside
   source-root is refused. With no path, `.` is passed explicitly: rg
   given no path searches stdin when it is a pipe, which it is under
   shell/sh. `-H` prints the file's name for a search of one file, which rg
   otherwise leaves out. `--null` ends each name with a NUL byte, so a
   name holding a colon is read whole. `--crlf` ends a line before CR LF,
   as the cache's search does. Returns vector of `rg-match` maps or nil."
  [pattern-str target-path glob-filter]
  (try
    (when (or (nil? target-path) (state/confined-path (state/source-root) target-path))
      (let [args (cond-> ["rg" "--no-heading" "--null" "--crlf" "-H" "-n" "-e" pattern-str]
                   glob-filter (into ["--glob" glob-filter])
                   true        (conj "--" (or target-path ".")))
            {:keys [out]} (apply shell/sh (concat args [:dir (state/source-root)]))]
      (when-not (str/blank? out)
        (into [] (keep rg-match) (str/split-lines out)))))
    (catch Exception _e nil)))

(defn ^{:stratum 1} filter-cached-files
  "Select the cached files a search covers, as a {path → content} map. A
   `target-path` covers the files at or beneath it, comparing canonical
   paths: ripgrep follows a link in the path it is given, so `..` after
   a link leads to the parent of the link's target. A `glob-filter`
   covers the paths it matches; with both, a file must be covered by
   both."
  [files target-path glob-filter]
  (let [target (some-> target-path canonical-path)]
    (cond->> files
      target-path (filter #(within? target (canonical-path (key %))))
      glob-filter (filter #(text/glob-matches? glob-filter (key %)))
      :always     (into {}))))

(defn- ^{:stratum 1} one-name-per-file
  "`files`, a {path → content} map, with one name kept for each file it
   holds under several, comparing canonical paths."
  [target-path files]
  (->> files
       (group-by #(or (canonical-path (key %)) (key %)))
       vals
       (map #(preferred-entry target-path %))
       (into {})))

(defn- ^{:stratum 1} uncached-results
  "The results from files that `files`, a {path → content} map, does not
   hold. Paths are compared as canonical paths, so a file cached under its
   absolute path, or reached through a link, still counts as held."
  [results files]
  (let [canonical (memoize canonical-path)
        held      (into #{} (keep canonical) (keys files))]
    (remove #(contains? held (canonical (:path %))) results)))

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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} grep-with-union
  "Search the cached files the path and glob cover, and with ripgrep every
   other file they cover, so a match in a file nothing has read yet is
   found too. A file the cache holds under several names is searched once,
   under the name the path gives when it is one of them, else under the
   shortest. A name `read-write/cache-stale?` proves out of date is left
   out, so a file that changed on disk since the cache recorded it is
   searched there. A pattern `cache-searchable?` refuses is searched with
   ripgrep alone.
   ripgrep skips hidden and git-ignored files. Returns
   {:matches :total}: at most `max-grep-results` matches, the cached files'
   first and then the others by path and line, and how many there were.
   Caches each file a returned match comes from that the cache did not
   hold, recording a miss for it; with no match, records one miss. A path
   outside source-root finds nothing."
  [pattern-str target-path glob-filter]
  (if (and target-path (nil? (state/resolve-source-path target-path)))
    {:matches [] :total 0}
    (let [files   (state/cached-files)
          scoped  (if (cache-searchable? pattern-str)
                    (->> (filter-cached-files files target-path glob-filter)
                         (remove (comp read-write/cache-stale? key))
                         (one-name-per-file target-path))
                    {})
          cached  (search-cached-files scoped pattern-str)
          found   (sort-by (juxt :path :line-number)
                           (uncached-results (shell-grep pattern-str target-path glob-filter) scoped))
          all     (into cached found)
          matches (vec (take max-grep-results all))]
      (cache-new-files! (uncached-results matches files) pattern-str)
      (when (empty? all)
        (state/record-miss! "context_grep"
                            {:pattern pattern-str :path target-path
                             :glob glob-filter :hit false}
                            0))
      {:matches matches :total (count all)})))
