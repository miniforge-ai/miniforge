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

   Layer 0: the key a failure is printed under, and the characters a
            cause line escapes
   Layer 1: telling the line that holds a failure from the child's other
            output, and putting a text on one line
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

(def ^{:stratum 0} line-escapes
  "How a cause shows the characters that would break it across lines,
   with backslashes doubled, so a text holding a backslash and `n` never
   reads as one that spans two lines."
  {\\ "\\\\" \newline "\\n" \return "\\r"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failure-line?
  "Whether LINE is the one that holds a failed check's EDN map: printed
   with namespace maps off, it starts with an opening brace, `failure-key`
   and a space."
  [line]
  (str/starts-with? line (str "{" failure-key " ")))

(defn ^{:stratum 1} one-line
  "TEXT on one line, escaped by `line-escapes`, so a change to any of its
   lines, or to where they break, changes it."
  [text]
  (str/escape text line-escapes))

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
  "The lines that name the cause of the failure CHAIN: each message, and
   each file the chain's data names, with REPO-ROOT's path taken out and
   each on one line (`one-line`), once each in chain order. Source
   positions are left out: they sit in other fields of the data, which an
   edit elsewhere in those files changes."
  [repo-root chain]
  (->> chain
       (mapcat (juxt :message :file))
       (remove nil?)
       (map (comp one-line (partial remedy/without-root repo-root)))
       distinct
       vec))

(comment
  (failure-chain "{:bb-task-classpath/failure [{:message \"boom\" :file nil}]}")
  (cause-lines "." [{:message "Could not locate a/b.bb, a/b.clj or a/b.cljc on classpath." :file nil}]))
