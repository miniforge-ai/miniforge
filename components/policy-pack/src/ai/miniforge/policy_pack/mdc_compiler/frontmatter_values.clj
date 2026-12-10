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
(ns ai.miniforge.policy-pack.mdc-compiler.frontmatter-values
  "MDC frontmatter scalar-value parsing: quote-stripping, backslash-escape
   expansion for literal-text fields, and the YAML-like value grammar
   (booleans, quoted strings, inline arrays, bare strings). Split out of
   `ai.miniforge.policy-pack.mdc-compiler`
   (rule 210: the parent namespace measured 9 real layers, max 3; each
   concern moves to its own layer-coherent file — same approach as the
   dag-orchestrator split, miniforge#1485, and the workflow-runner
   split, miniforge#1662)."
  (:require
   [ai.miniforge.policy-pack.glob.char-class :as char-class]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} strip-quotes
  "Strip surrounding single or double quotes from a string."
  [s]
  (cond
    (and (str/starts-with? s "\"") (str/ends-with? s "\"")) (subs s 1 (dec (count s)))
    (and (str/starts-with? s "'")  (str/ends-with? s "'"))  (subs s 1 (dec (count s)))
    :else s))

;; A comma separates items only outside quotes, outside a `{...}` group and
;; outside a glob character class, so `src/{a,b}/**` and `a[,]b` each stay
;; one item, quoted or not. A class is one opaque run, ended where
;; `char-class/span` ends it for `glob->regex`: a `{`, `}` or `,` inside
;; `a[{]b` is a literal, so it neither opens a group nor splits. A quote
;; opens a quoted item only as the item's first non-blank character, so the
;; apostrophe in `owner's-guide.md` is text; inside quotes a `[` is text. A
;; backslash, except inside single quotes, keeps itself and the next
;; character in the item and changes no quote, brace or class state, so
;; `dir/\{x` opens no group. Blank items after the last comma are dropped,
;; as `str/split` dropped them, so `[a,]` is `["a"]`; a quoted empty item
;; `""` is not blank.
(defn- ^{:stratum 0} split-array-items
  "The items of an inline array's inner text, untrimmed."
  [^String inner]
  (let [n (count inner)]
    (loop [i 0 open-quote nil depth 0 item (StringBuilder.) items []]
      (if (>= i n)
        (->> (conj items (str item)) rseq (drop-while str/blank?) reverse vec)
        (let [c         (.charAt inner i)
              class-end (:end (char-class/span inner i))]
          (cond
            (and (= c \\) (< (inc i) n) (not= open-quote \'))
            (recur (+ i 2) open-quote depth (.append item (subs inner i (+ i 2))) items)
            open-quote (recur (inc i) (when-not (= c open-quote) open-quote) depth (.append item c) items)
            (and (#{\" \'} c) (str/blank? item)) (recur (inc i) c depth (.append item c) items)
            class-end (recur (inc class-end) nil depth (.append item (subs inner i (inc class-end))) items)
            (= c \{) (recur (inc i) nil (inc depth) (.append item c) items)
            (and (= c \}) (pos? depth)) (recur (inc i) nil (dec depth) (.append item c) items)
            (and (= c \,) (zero? depth)) (recur (inc i) nil depth (StringBuilder.) (conj items (str item)))
            :else (recur (inc i) nil depth (.append item c) items)))))))

(def ^{:stratum 0} ^:private escape-sequence-re
  "One backslash plus the character it escapes. `.` excludes a newline, so a
   value's trailing lone backslash simply does not match and survives as-is."
  #"\\(.)")

(defn- ^{:stratum 0} expand-escape
  "Expand one `escape-sequence-re` match into the character it denotes.

   `\\n`, `\\t` and `\\\\` are the recognized escapes. Every other sequence —
   `\\s`, `\\d`, `\\b`, `\\(`, `\\.` — is returned verbatim, including its
   backslash, so a value that is regex source passes through byte-for-byte."
  [[match escaped-char]]
  (case escaped-char
    "n"  "\n"
    "t"  "\t"
    "\\" "\\"
    match))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unescape-literal-text
  "Expand `\\n`, `\\t` and `\\\\` in a frontmatter value that is literal text;
   every other backslash sequence, and any non-string, is returned unchanged.
   One left-to-right pass, so `\\\\n` is a backslash followed by `n`.

   Only for literal-text fields. Regex source (`detection.pattern`,
   `detection.emailPattern`) and regex replacement strings
   (`remediation.replacement`) must not pass through it: expanding escapes
   there would change what a rule matches. The caller knows the field."
  [s]
  (if (string? s)
    (str/replace s escape-sequence-re expand-escape)
    s))

(defn- ^{:stratum 1} parse-inline-array
  "Parse a JSON/YAML-style inline array string: [\"a\", \"b\", c].

   Arguments:
   - s - String starting with [ and ending with ]

   Returns:
   - Vector of parsed string items, or empty vector for empty array."
  [s]
  (let [inner (-> s
                  (str/replace #"^\[" "")
                  (str/replace #"\]$" "")
                  str/trim)]
    (if (str/blank? inner)
      []
      (mapv (comp strip-quotes str/trim) (split-array-items inner)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} parse-frontmatter-value
  "Parse a single YAML-like frontmatter value string into a Clojure value.

   Handles: booleans, quoted strings, inline arrays, bare strings."
  [raw]
  (let [v (str/trim raw)]
    (cond
      (= v "true")               true
      (= v "false")              false
      (str/starts-with? v "[")   (parse-inline-array v)
      :else                      (strip-quotes v))))
