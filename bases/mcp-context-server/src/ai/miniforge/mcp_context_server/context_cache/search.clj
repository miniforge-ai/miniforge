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
  "Grep and glob over the context cache and source-root. Glob
   returns the cached paths that match plus any further matches a walk of
   source-root finds. Grep searches the cached files and, with ripgrep, the
   others, caching the files new to it whose matches it returns. Both record
   misses for what the cache lacked."
  (:require [ai.miniforge.mcp-context-server.context-cache.read-write :as read-write]
            [ai.miniforge.mcp-context-server.context-cache.state :as state]
            [ai.miniforge.mcp-context-server.context-cache.text :as text]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-grep-results
  "Most matching lines one context_grep call returns, as an agent cannot
   read thousands; past this many, the response says how many there were."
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
  "Of `entries`, names of one cached file, the one to search it under: a
   name `read-write/cache-stale?` does not prove out of date before one it
   does, then the entry named `target-path`, then the shortest name."
  [target-path entries]
  (let [rank (juxt (comp read-write/cache-stale? key) #(not= target-path (key %)) (comp count key) key)]
    (first (sort-by rank entries))))

(defn- ^{:stratum 0} cache-searchable?
  "Whether Java's regex engine finds in cached text what ripgrep would for
   `pattern-str`: Java must compile it (ripgrep reads some patterns Java
   rejects, such as `(?P<name>...)`), and it must hold no POSIX class such
   as `[:digit:]`, which Java reads as its characters, nor turn on
   case-insensitive matching (`(?i)`), as Java folds `İ` and `ı` to `i`."
  [pattern-str]
  (and (string? pattern-str)
       (not (re-find #"\[:\^?[a-z]+:\]" pattern-str))
       (not (re-find #"\(\?[a-zA-Z]*i" pattern-str))
       (try
         (some? (text/compile-pattern pattern-str))
         (catch java.util.regex.PatternSyntaxException _e false))))

(defn- ^{:stratum 0} search-place
  "How a search reads the file cached as `path`: :cache, its cached text
   with Java, when `searchable?` and `read-write/cache-stale?` is false;
   :disk, by name with ripgrep, when `read-write/disk-current?`; else
   :pipe, its cached text with ripgrep."
  [searchable? [path _]]
  (cond (and searchable? (not (read-write/cache-stale? path))) :cache
        (read-write/disk-current? path)                         :disk
        :else                                                   :pipe))

(defn- ^{:stratum 0} search-cached-files
  "Grep across a map of {path → content} for a pattern.
   Returns a flat vector of grep result maps."
  [files-map pattern-str]
  (into [] (mapcat (fn [[path content]] (text/grep-file path content pattern-str))) files-map))

(defn- ^{:stratum 0} rg-match
  "One line of `rg --null -n` output as {:path :line-number :text}: the
   name ends at the NUL byte, the number at the next colon. Nil for a line
   without a number, such as rg's note that a named file is binary."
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
  "Cache the files results come from, which the caller found uncached.
   Records a miss for each newly cached file."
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
  "Search `paths` under source-root with ripgrep, which skips hidden and
   git-ignored files in a directory it walks but not a file it is named;
   or, given `content`, that text on stdin, named as the one path. The pattern
   follows `-e` and paths `--`, so none is read as a flag (`--pre=<cmd>`
   runs a program); paths outside source-root are dropped, and with none
   rg is not run, as it would read stdin. `-H` names the file of a one-file
   search, `--null` ends a name with NUL so a colon in it is kept, and
   `--crlf` ends a line before CR LF. Returns `rg-match` maps or nil."
  [pattern-str paths glob-filter content]
  (try
    (when-let [paths (seq (cond->> paths
                            (nil? content) (filter #(state/confined-path (state/source-root) %))))]
      (let [args (cond-> ["rg" "--no-heading" "--null" "--crlf" "-H" "-n" "-e" pattern-str]
                   glob-filter (into ["--glob" glob-filter])
                   true        (into (cons "--" (if content ["-"] paths))))
            {:keys [out]} (apply shell/sh (concat args [:dir (state/source-root)]
                                                  (when content [:in content])))]
      (when-not (str/blank? out)
        (cond->> (into [] (keep rg-match) (str/split-lines out))
          content (mapv #(assoc % :path (first paths)))))))
    (catch Exception _e nil)))

(defn ^{:stratum 1} filter-cached-files
  "The cached files a search covers, as a {path → content} map: those at
   or beneath `target-path`, by canonical path as ripgrep follows links,
   and matching `glob-filter`, when given."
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
  "Search the files the path and glob cover: each cached file once, as
   `search-place` says, under the name `preferred-entry` picks, and the
   rest with ripgrep's walk, which skips hidden and git-ignored files.
   Returns {:matches :total}: at most `max-grep-results` matches, Java's
   first, then the rest by path and line. Caches each uncached file a
   returned match is from, recording a miss; with no match, records one
   miss. A path outside source-root finds nothing."
  [pattern-str target-path glob-filter]
  (if (and target-path (nil? (state/resolve-source-path target-path)))
    {:matches [] :total 0}
    (let [files   (state/cached-files)
          covered (one-name-per-file target-path (filter-cached-files files target-path glob-filter))
          {:keys [cache disk pipe]} (group-by (partial search-place (cache-searchable? pattern-str)) covered)
          walked  (shell-grep pattern-str [(or target-path ".")] glob-filter nil)
          named   (shell-grep pattern-str (map key disk) nil nil)
          piped   (mapcat (fn [[path text]] (shell-grep pattern-str [path] nil text)) pipe)
          cached  (search-cached-files cache pattern-str)
          found   (sort-by (juxt :path :line-number) (concat (uncached-results walked covered) named piped))
          all     (into cached found)
          matches (vec (take max-grep-results all))]
      (cache-new-files! (uncached-results matches files) pattern-str)
      (when (empty? all)
        (state/record-miss! "context_grep"
                            {:pattern pattern-str :path target-path
                             :glob glob-filter :hit false}
                            0))
      {:matches matches :total (count all)})))
