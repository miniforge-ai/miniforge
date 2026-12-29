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
(ns ai.miniforge.repo-index.blob-content
  "Chunk reducing functions over one blob's bytes (`scanner-git/read-blobs!`):
   `(rf)` starts, `(rf acc buf n)` takes N more bytes of BUF and may return
   `reduced` to take no more, `(rf acc)` gives the result. Each gives what
   a disk read gives for the same bytes: `line-count` the scanner's count,
   `first-lines` `get-file`'s capped read, `text` the search index's read."
  (:require [clojure.string :as str])
  (:import (java.io ByteArrayOutputStream)
           (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} line-count
  "A blob's line count as `line-seq` gives it, as the scanner's disk read
   counts: a line ends at a line feed, a carriage return, or the two
   together, and a last line with no end counts too. It keeps no byte."
  ([] [0 false false])
  ([[n _ tail?]] (if tail? (inc n) n))
  ([[n cr? tail?] ^bytes buf n-bytes]
   (loop [i 0 n (long n) cr? cr? tail? tail?]
     (if (< i (long n-bytes))
       (case (long (aget buf i))
         10 (recur (inc i) (if cr? n (inc n)) false false)
         13 (recur (inc i) (inc n) true false)
         (recur (inc i) n false true))
       [n cr? tail?]))))

(defn ^{:stratum 0} text
  "A blob's whole text as the search index reads a file on disk: `slurp`'s
   UTF-8, a malformed byte read as U+FFFD. It keeps every byte and decodes
   them once at the end, so a character split across reads decodes whole."
  ([] (ByteArrayOutputStream.))
  ([^ByteArrayOutputStream kept] (.toString kept StandardCharsets/UTF_8))
  ([^ByteArrayOutputStream kept ^bytes buf n-bytes] (.write kept buf 0 (int n-bytes)) kept))

(defn- ^{:stratum 0} lines-result
  "`get-file`'s fields for LINES, the lines it keeps."
  [lines truncated?]
  {:content (str/join "\n" lines) :lines (count lines) :truncated? truncated?})

(defn- ^{:stratum 0} after-cap
  "Scan N-BYTES of BUF from I, past the cap, for a line that is not empty:
   any byte but a line feed, or a carriage return that no line feed
   follows. STATE is `first-lines`'s; a `reduced` state once one is found."
  [state ^bytes buf i n-bytes]
  (loop [i (long i) cr? (:cr? state) lf? (:lf? state)]
    (if (< i (long n-bytes))
      (case (long (aget buf i))
        10 (recur (inc i) false true)
        13 (if cr? (reduced (assoc state :more? true)) (recur (inc i) true lf?))
        (reduced (assoc state :more? true)))
      (assoc state :cr? cr? :lf? lf?))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} first-lines
  "A reducing function for a blob's first MAX-LINES lines as `get-file`
   reads a file on disk, {:content :lines :truncated?}. It keeps the bytes
   up to the MAX-LINES-th line feed; past that it looks only for a line
   that is not empty, which makes the read truncated, and stops there."
  [max-lines]
  (fn first-lines-rf
    ([] {:kept (ByteArrayOutputStream.) :lfs 0 :cr? false :lf? false :more? false})
    ([{:keys [^ByteArrayOutputStream kept lfs cr? lf? more?]}]
     (let [text (String. (.toByteArray kept) StandardCharsets/UTF_8)]
       (cond
         (< lfs max-lines) (lines-result (str/split-lines text) false)
         (zero? max-lines) (lines-result [] (or (not lf?) more? cr?))
         (or more? cr?)    (lines-result (butlast (str/split text #"\r?\n" -1)) true)
         :else             (lines-result (str/split-lines text) false))))
    ([{:keys [^ByteArrayOutputStream kept lfs] :as state} ^bytes buf n-bytes]
     (loop [i 0 lfs (long lfs)]
       (cond
         (>= lfs max-lines) (do (.write kept buf 0 (int i))
                                (after-cap (assoc state :lfs lfs) buf i n-bytes))
         (< i (long n-bytes)) (recur (inc i) (if (= 10 (long (aget buf i))) (inc lfs) lfs))
         :else (do (.write kept buf 0 (int n-bytes)) (assoc state :lfs lfs)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (let [bs (.getBytes "a\r\nb\rc")] (line-count (line-count (line-count) bs (alength bs))))
  :leave-this-here)
