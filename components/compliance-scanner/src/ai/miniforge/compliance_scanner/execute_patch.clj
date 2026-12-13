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
(ns ai.miniforge.compliance-scanner.execute-patch
  "File-patching logic, split out of `execute` (rule 210: a fifth real
   layer there is the signal to split it).

   Layer 0: Line/prepend/append violation helpers (pure)
   Layer 1: Whole-file content patching (pure)
   Layer 2: On-disk file patching (I/O)"
  (:require [ai.miniforge.anomaly.interface         :as anomaly]
            [ai.miniforge.compliance-scanner.symlink  :as symlink]
            [clojure.string                           :as str]))

;------------------------------------------------------------------------------ Layer 0

;; File patch helpers
(defn- ^{:stratum 0} apply-line-replacement
  "Replace :current with :suggested on the violation's line.
   lines is a vector of strings (0-indexed). line numbers in violations are 1-indexed.
   With a 1-based :column the replacement goes at that column, and only when
   the line still holds :current there; the first occurrence of :current
   may be a different one. Without a :column it replaces the first occurrence."
  [lines violation]
  (let [idx       (dec (get violation :line 1))
        current   (get violation :current "")
        suggested (get violation :suggested)
        line      (get lines idx "")
        start     (some-> (get violation :column) dec)
        end       (when start (+ start (count current)))]
    (cond
      (not (and suggested (< idx (count lines))))
      lines

      (nil? start)
      (if (str/includes? line current)
        (update lines idx str/replace-first current suggested)
        lines)

      (and (<= 0 start) (<= end (count line)) (= current (subs line start end)))
      (assoc lines idx (str (subs line 0 start) suggested (subs line end)))

      :else
      lines)))

(defn- ^{:stratum 0} prepend-violation?
  "True when the pack rule declares `remediation.type` prepend. The declared
   type is the only trigger; a rule id never is."
  [violation]
  (= :prepend (get violation :remediation-type)))

(defn- ^{:stratum 0} append-violation?
  "Return true if a violation is an append-type remediation."
  [violation]
  (= :append (get violation :remediation-type)))

(defn- ^{:stratum 0} apply-prepend
  "Prepend content from the violation's remediation template."
  [content violation]
  (let [template (get violation :remediation-template)]
    (if template
      (str template "\n" content)
      content)))

(defn- ^{:stratum 0} apply-append
  "Append content from the violation's remediation template."
  [content violation]
  (let [template (get violation :remediation-template)]
    (if template
      (if (str/ends-with? content "\n")
        (str content template "\n")
        (str content "\n" template "\n"))
      content)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} patch-file-content
  "Apply all violations for one file to its string content. Pure — no I/O.

   Line-replacement violations are applied bottom-up (descending line number,
   then descending column) so prior edits do not shift subsequent line indices
   or the columns of earlier matches on the same line. Prepend violations
   are applied after all line edits (they add content at position 0). Append
   violations are applied last (they add content at end of file)."
  [content violations]
  (let [prepend-viols (filter prepend-violation? violations)
        append-viols  (filter append-violation? violations)
        line-viols    (remove #(or (prepend-violation? %) (append-violation? %)) violations)
        ;; Preserve trailing newline: split with limit -1 keeps trailing empty segment
        lines         (str/split content #"\n" -1)
        patched-lines (reduce apply-line-replacement lines
                              (sort-by (juxt :line #(get % :column 0))
                                       #(compare %2 %1)
                                       line-viols))
        patched       (str/join "\n" patched-lines)
        ;; Apply prepends then appends
        patched       (if (seq prepend-viols)
                        (apply-prepend patched (first prepend-viols))
                        patched)
        patched       (if (seq append-viols)
                        (reduce apply-append patched append-viols)
                        patched)]
    patched))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} patch-file!
  "Apply auto-fixable violations to a file on disk. No-op if content is unchanged.
   Returns the absolute file path. When `file`, or a directory between
   `repo-path` and it, is a symbolic link, nothing is read or written and an
   `:invalid-input` anomaly naming `file` is returned: the link can point
   outside the repo. The read and the write each check again
   (`symlink/read-in-repo`, `symlink/write-in-repo!`), so a link put in
   place of `file`, or of a directory above it, after that check gives the
   same anomaly. Any other I/O error, such as a missing file, gives a
   `:fault` anomaly."
  [repo-path file violations]
  (if (symlink/symlinked? repo-path file)
    (symlink/refusal file)
    (let [content (symlink/read-in-repo repo-path file)]
      (if (anomaly/anomaly? content)
        content
        (let [patched (patch-file-content content violations)]
          (or (when (not= content patched)
                (symlink/write-in-repo! repo-path file patched))
              (str repo-path "/" file)))))))
