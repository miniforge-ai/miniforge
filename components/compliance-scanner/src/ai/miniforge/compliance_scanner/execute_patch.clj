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

   Layer 0: Line/prepend/append violation helpers (pure); writing a file
            without following a final link; the error a final link raises
   Layer 1: Whole-file content patching (pure)
   Layer 2: On-disk file patching (I/O)"
  (:require [ai.miniforge.anomaly.interface         :as anomaly]
            [ai.miniforge.compliance-scanner.messages :as msg]
            [ai.miniforge.compliance-scanner.symlink  :as symlink]
            [clojure.java.io                          :as io]
            [clojure.string                           :as str])
  (:import [java.io IOException]
           [java.nio.file Files LinkOption OpenOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

;; File patch helpers
(defn- ^{:stratum 0} apply-line-replacement
  "Replace the first occurrence of :current with :suggested on the violation's line.
   lines is a vector of strings (0-indexed). line numbers in violations are 1-indexed."
  [lines violation]
  (let [idx       (dec (get violation :line 1))
        current   (get violation :current "")
        suggested (get violation :suggested)]
    (if (and suggested (< idx (count lines)) (str/includes? (get lines idx "") current))
      (update lines idx str/replace-first current suggested)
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

(def ^{:stratum 0} ^:private nofollow-write
  (into-array OpenOption [StandardOpenOption/WRITE StandardOpenOption/TRUNCATE_EXISTING
                          LinkOption/NOFOLLOW_LINKS]))

(defn- ^{:stratum 0} symlink-refusal
  "The `:invalid-input` anomaly for `file`, which is, or sits under, a
   symbolic link and so is not patched."
  [file]
  (anomaly/anomaly :invalid-input
                   (msg/t :execute/symlink-refused {:file file})
                   {:file file :reason :symlink}))

(defn- ^{:stratum 0} final-link-error?
  "True when `e` is the error an open with NOFOLLOW_LINKS raises because the
   path's last component is a symbolic link (ELOOP). JDK 21 and Babashka
   raise a plain `IOException`, not a `FileSystemException`, so the match
   is on the system's ELOOP text."
  [^IOException e]
  (boolean (re-find #"ELOOP|Too many levels of symbolic links" (str (.getMessage e)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-nofollow!
  "Replace the contents of existing file `path` with `text`, opened without
   following a final link, so a link swapped in after the check is refused
   rather than written through. The file keeps its mode."
  [path text]
  (Files/write path (.getBytes ^String text "UTF-8") nofollow-write))

(defn ^{:stratum 1} patch-file-content
  "Apply all violations for one file to its string content. Pure — no I/O.

   Line-replacement violations are applied bottom-up (descending line number) so
   prior edits do not shift subsequent line indices. Prepend violations
   are applied after all line edits (they add content at position 0). Append
   violations are applied last (they add content at end of file)."
  [content violations]
  (let [prepend-viols (filter prepend-violation? violations)
        append-viols  (filter append-violation? violations)
        line-viols    (remove #(or (prepend-violation? %) (append-violation? %)) violations)
        ;; Preserve trailing newline: split with limit -1 keeps trailing empty segment
        lines         (str/split content #"\n" -1)
        patched-lines (reduce apply-line-replacement lines (sort-by :line > line-viols))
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
   outside the repo. A link put in place of `file` after that check makes
   the read or write fail on the link, and gives the same anomaly."
  [repo-path file violations]
  (if (symlink/symlinked? repo-path file)
    (symlink-refusal file)
    ;; rule 211: plain try, as compliance-scanner has no slingshot. Only the
    ;; final-link error becomes data; any other I/O error is rethrown.
    (try
      (let [f       (io/file (str repo-path) file)
            content (symlink/read-nofollow f)
            patched (patch-file-content content violations)]
        (when-not (= content patched)
          (write-nofollow! (.toPath f) patched))
        (str repo-path "/" file))
      (catch IOException e
        (if (final-link-error? e)
          (symlink-refusal file)
          (throw e))))))
