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
(ns ai.miniforge.mcp-context-server.context-cache.text
  "Pure helpers for the context cache: token estimation, line slicing,
   glob matching, and grep over one file's content."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Pure helpers
(def ^{:stratum 0} ^:private chars-per-token
  "Approximate characters per token for estimation."
  4)

(defn ^{:stratum 0} apply-offset-limit
  "Apply line-based offset and limit to content string.
   offset is the 1-based number of the first line to return, as in the Read
   tool context_read replaces; nil, 0 and 1 all start at the first line.
   limit is max lines to return.

   An agent passes offset 1 to read a file from its top. Read as a 0-based
   index, that dropped the file's first line, and an agent that wrote the
   file back from that read deleted the line."
  [content offset limit]
  (let [lines   (str/split-lines (or content ""))
        skipped (max 0 (dec (or offset 0)))
        sliced  (drop skipped lines)
        limited (if limit (take limit sliced) sliced)]
    (str/join "\n" limited)))

(defn ^{:stratum 0} glob-matches?
  "Check if a path matches a glob pattern.
   Supports * (single segment) and ** (any depth)."
  [pattern path]
  (let [regex-str (-> pattern
                      (str/replace "." "\\.")
                      (str/replace "**/" "<<<GLOBSTAR>>>")
                      (str/replace "**" "<<<GLOBSTAR2>>>")
                      (str/replace "*" "[^/]*")
                      (str/replace "<<<GLOBSTAR>>>" "(.*/)?")
                      (str/replace "<<<GLOBSTAR2>>>" ".*"))
        regex (re-pattern (str "^" regex-str "$"))]
    (boolean (re-matches regex path))))

(defn ^{:stratum 0} compile-pattern
  "`pattern-str` as a Java regex whose classes cover Unicode, as ripgrep's
   do: `\\d` matches any decimal digit, not only 0-9. Its case-insensitive
   matching folds some letters ripgrep's does not, such as `İ` and `ı`.
   Throws PatternSyntaxException when Java cannot compile it."
  [pattern-str]
  (java.util.regex.Pattern/compile pattern-str java.util.regex.Pattern/UNICODE_CHARACTER_CLASS))

(defn ^{:stratum 0} format-grep-results
  "Format grep results as path:line:text lines."
  [results]
  (->> results
       (map (fn [{:keys [path line-number text]}]
              (str path ":" line-number ":" text)))
       (str/join "\n")))

(defn ^{:stratum 0} count-occurrences
  "How many positions in `content` the non-empty string `s` starts at.
   Overlapping ones count too: \"aa\" starts at two positions in \"aaa\"."
  [content s]
  (->> (iterate #(str/index-of content s (inc %)) -1)
       rest
       (take-while some?)
       count))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} grep-file
  "Search a file's content for a regex pattern, compiled by
   `compile-pattern`, a line at a time as ripgrep reads lines with
   `--crlf`: a line ends before CR LF or LF, a blank line at the end of
   the file is a line, and the newline that ends the last line starts
   none. Returns vector of {:path :line-number :text} for matching lines."
  [path content pattern-str]
  (try
    (let [pattern (compile-pattern pattern-str)
          parts   (str/split content #"\r?\n" -1)
          lines   (cond-> parts (= "" (peek parts)) pop)]
      (->> lines
           (map-indexed (fn [idx line]
                          (when (re-find pattern line)
                            {:path path :line-number (inc idx) :text line})))
           (filter some?)
           vec))
    (catch Exception _e [])))

(defn ^{:stratum 1} estimate-tokens
  "Estimate token count from a string (~4 chars per token)."
  [s]
  (if (string? s)
    (int (Math/ceil (/ (count s) chars-per-token)))
    0))
