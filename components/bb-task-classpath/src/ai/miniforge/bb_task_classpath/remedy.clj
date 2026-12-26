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
(ns ai.miniforge.bb-task-classpath.remedy
  "What a failed load check says to add to a task's :extra-paths.
   Babashka names a namespace it cannot locate by its classpath path;
   the brick whose src directory holds that path is the entry to add.

   Layer 0: the names Babashka and the workspace use, taking a
            checkout's path out of a report, and taking a report field
            off the end of a message
   Layer 1: a failure's message, the file its location names, the
            missing namespace, and the bricks that hold it
   Layer 2: the lines that name a failure's cause"
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} missing-namespace-pattern
  "Babashka's error for a require no classpath entry satisfies. It names
   the .bb file first (`Could not locate a/b_c/d.bb, a/b_c/d.clj or
   ...`), so the group is the classpath path without an extension."
  #"Could not locate (\S+?)\.bb,")

(def ^{:stratum 0} cause-line-pattern
  "How Babashka's error report starts the line that names a failure's
   cause (`Message:  Could not locate ...`). Its other lines give source
   positions, the code around them and the stack, which an edit elsewhere
   in those files changes."
  #"^Message:\s")

(def ^{:stratum 0} section-rule-pattern
  "The rule that starts each section of Babashka's error report
   (`----- Context ---...`). A failure's message and the fields after it
   end at the next one."
  #"^----- \S.* -+$")

(def ^{:stratum 0} report-field-patterns
  "How the fields Babashka's error report prints after a failure's
   message start, last first. Each takes one line and is printed only when
   it has a value. They are taken off the end, so a line of the message
   that starts the way a field does stays in the message."
  [#"^Phase:\s" #"^Location:\s" #"^Data:\s"])

(def ^{:stratum 0} location-line-pattern
  "How Babashka's error report starts the line that says where a failure
   is (`Location: path/to/file.clj:41:3`)."
  #"^Location:\s")

(def ^{:stratum 0} position-pattern
  "The line and column, or the line alone, after the file a location
   names. An edit above the failure in that file moves them."
  #":\d+(?::\d+)?$")

(def ^{:stratum 0} line-break
  "What joins the lines of one message into one cause line: the escape a
   printed string shows for a newline."
  "\\n")

(def ^{:stratum 0} message-escapes
  "How a message line's own backslashes print in its cause line: doubled,
   so a message that holds a backslash and `n` never reads as one that
   spans two lines."
  {\\ "\\\\"})

(def ^{:stratum 0} brick-kinds
  "Workspace directories whose subdirectories are bricks, each with its
   own src directory."
  ["components" "bases"])

(def ^{:stratum 0} source-extensions
  "The extensions Babashka tries for a namespace's classpath path."
  [".clj" ".cljc" ".bb"])

(defn ^{:stratum 0} without-root
  "TEXT with REPO-ROOT's absolute path and the separator after it taken
   out, so the paths Babashka prints read the same in every checkout."
  [repo-root text]
  (str/replace (str text)
               (str (.getCanonicalPath (io/file repo-root)) java.io.File/separator)
               ""))

(defn ^{:stratum 0} without-last-field
  "LINES without their last line when FIELD-PATTERN matches it, and
   without the blank lines at their end before and after it."
  [lines field-pattern]
  (let [trim  #(->> % reverse (drop-while str/blank?) reverse vec)
        lines (trim lines)]
    (trim (cond-> lines
            (some->> (peek lines) (re-find field-pattern)) pop))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} message-line
  "The message LINES start with, as one line: its first line, then the
   lines before the report's next section, less the fields the report
   prints after a message (`report-field-patterns`) and the blank lines
   around them, each escaped by `message-escapes` and joined by
   `line-break`, so a change to any of them, or to where they break,
   changes the line."
  [lines]
  (let [section (take-while #(not (re-find section-rule-pattern %)) (rest lines))]
    (->> (reduce without-last-field section report-field-patterns)
         (cons (first lines))
         (map #(str/escape % message-escapes))
         (str/join line-break))))

(defn ^{:stratum 1} location-file
  "The location LINE without its position (`position-pattern`): the file
   it names, which an edit elsewhere in that file leaves as it was."
  [line]
  (str/replace line position-pattern ""))

(defn ^{:stratum 1} missing-resource
  "The classpath path, without its extension, of the namespace OUTPUT
   says Babashka could not locate, or nil when OUTPUT names none."
  [output]
  (some->> output (re-find missing-namespace-pattern) second))

(defn ^{:stratum 1} extra-paths-for
  "The directories under REPO-ROOT that put RESOURCE on a classpath: the
   src directory of each brick holding RESOURCE as a source file, relative
   to REPO-ROOT. A brick's resources directory is left out, so whether the
   brick has one does not change what a failure names."
  [repo-root resource]
  (vec (for [kind  brick-kinds
             brick (sort (.list (io/file repo-root kind)))
             :let  [src (str kind "/" brick "/src")]
             :when (some #(.isFile (io/file repo-root src (str resource %)))
                         source-extensions)]
         src)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cause-lines
  "The lines of OUTPUT that name a failure's cause: one per message
   (`message-line`), and the file each location line names
   (`location-file`), so the same message in another file is another
   cause."
  [output]
  (->> (str/split-lines (str output))
       (iterate rest)
       (take-while seq)
       (keep (fn [[line :as lines]]
               (cond
                 (re-find cause-line-pattern line)    (message-line lines)
                 (re-find location-line-pattern line) (location-file line))))
       vec))

(comment
  (missing-resource "Could not locate ai/miniforge/x/interface.bb, ai/miniforge/x/interface.clj")
  (extra-paths-for "." "ai/miniforge/bb_task_classpath/core"))
