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
(ns ai.miniforge.bb-task-classpath.failure
  "The failure a check's child reports, and the lines that name its
   cause. The child prints it as one EDN line under `failure-key`, the
   message and file of the exception and of each cause. Babashka's own
   report cannot be read: a message in it can look like its fields.

   Layer 0: the key a failure is printed under, the file name of no file,
            and taking the reader's position out of a message
   Layer 1: telling the line that holds a failure from the child's other
            output, and one cause as one line
   Layer 2: the failure a check printed, and the lines that name its
            cause"
  (:require [ai.miniforge.bb-task-classpath.remedy :as remedy]
            [clojure.edn :as edn]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} failure-key
  "The key of the one-line EDN map a failed check's child prints to
   stderr: each exception of its chain as a message and a file or nil."
  :bb-task-classpath/failure)

(def ^{:stratum 0} no-source-file
  "The file Babashka names for a form read from no file, such as the
   check's own program: not a file of the checkout."
  "NO_SOURCE_PATH")

(defn ^{:stratum 0} without-position
  "MESSAGE without the reader's position, as in `to match ( at [2,1]` or
   `[2 8]`, of the opening delimiter an unclosed or unmatched one was to
   match: an edit above it moves that position. Only a position after one
   of the reader's delimiters `\"`, `(`, `[` and `{` is taken out."
  [message]
  (str/replace message #"(to match [\"(\[{]) at \[\d+[, ]\d+\]" "$1"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failure-line?
  "Whether LINE holds a failed check's EDN map, which, with namespace
   maps off, starts with an opening brace, `failure-key` and a space."
  [line]
  (str/starts-with? line (str "{" failure-key " ")))

(defn ^{:stratum 1} cause-line
  "One exception of a failure chain as one line: the EDN vector of its
   message and, when its data names one other than `no-source-file`, its
   file, both without REPO-ROOT's path and the message `without-position`;
   nil when it has neither. EDN escapes a line break, and a file moved to
   another exception changes the lines."
  [repo-root {:keys [message file]}]
  (let [text  (some->> message (remedy/without-root repo-root) without-position)
        place (when-not (= no-source-file file)
                (some->> file (remedy/without-root repo-root)))]
    (when (or text place)
      (pr-str (cond-> [text] place (conj place))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure-chain
  "The exception chain under `failure-key` in the last line of OUTPUT
   that `failure-line?` holds for, the line a failed child prints last;
   nil when no line does, as when the child failed before its program ran."
  [output]
  (some->> (str/split-lines (str output))
           (filter failure-line?)
           last
           edn/read-string
           failure-key))

(defn ^{:stratum 2} cause-lines
  "The lines that name the cause of the failure CHAIN: the `cause-line` of
   each exception in it, once each, in chain order."
  [repo-root chain]
  (->> chain
       (keep (partial cause-line repo-root))
       distinct
       vec))

(comment
  (failure-chain "{:bb-task-classpath/failure [{:message \"boom\" :file nil}]}")
  (cause-lines "." [{:message "Could not locate a/b.bb, a/b.clj or a/b.cljc on classpath." :file nil}]))
