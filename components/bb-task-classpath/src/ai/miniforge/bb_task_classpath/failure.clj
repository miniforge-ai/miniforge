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
   cause. The child reports a failure as data, not as Babashka's printed
   report: one EDN line under `failure-key`, the message and the file of
   the exception and of each of its causes. Babashka's report is prose
   whose message can hold lines that read like its fields and section
   rules, so no reading of it can tell where a message ends.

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
   stderr: the exception and each of its causes, each as its message and
   the file its data names, or nil."
  :bb-task-classpath/failure)

(def ^{:stratum 0} no-source-file
  "The file Babashka names for a form read from no file, such as the
   check's own program: not a file of the checkout."
  "NO_SOURCE_PATH")

(defn ^{:stratum 0} without-position
  "MESSAGE without the position Babashka's reader gives for the opening
   delimiter an unclosed or unmatched one was to match, as in `to match (
   at [2,1]` or `to match [ at [2 8]`. An edit above it moves that
   position, and the message names the same cause without it. The
   reader's opening delimiter is one of `\"`, `(`, `[` and `{`, so a
   position after any other text stays."
  [message]
  (str/replace message #"(to match [\"(\[{]) at \[\d+[, ]\d+\]" "$1"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failure-line?
  "Whether LINE is the one that holds a failed check's EDN map: printed
   with namespace maps off, it starts with an opening brace, `failure-key`
   and a space."
  [line]
  (str/starts-with? line (str "{" failure-key " ")))

(defn ^{:stratum 1} cause-line
  "One exception of a failure chain as one line: the EDN vector of its
   message and, when its data names one other than `no-source-file`, its
   file, with REPO-ROOT's path taken out of both and the message
   `without-position`; nil when it has neither. EDN escapes a line break,
   and the file stays beside its own message, so moving a file from one
   exception to another changes the lines."
  [repo-root {:keys [message file]}]
  (let [text  (some->> message (remedy/without-root repo-root) without-position)
        place (when-not (= no-source-file file)
                (some->> file (remedy/without-root repo-root)))]
    (when (or text place)
      (pr-str (cond-> [text] place (conj place))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure-chain
  "The exception chain a failed check's child printed in OUTPUT: the
   last line `failure-line?` holds true for, read as EDN, under
   `failure-key`; nil when no line does, as when the child failed before
   its program ran. The child prints that line last, right before it
   exits."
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
