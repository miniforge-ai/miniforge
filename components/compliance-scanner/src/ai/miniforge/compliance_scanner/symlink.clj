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
(ns ai.miniforge.compliance-scanner.symlink
  "Symbolic links under a repo root. The scanner neither reads nor writes
   through one: a tracked link, or a directory replaced by a link, can
   point outside the repo.

   Layer 0: the per-component link check, the real-path recheck, the
            error an open raises on a final link
   Layer 1: a read and a write that do not follow a final link
   Layer 2: the recheck and that read or write together, for a file
            under a repo root"
  (:require [clojure.java.io :as io])
  (:import [java.io IOException]
           [java.nio.file Files LinkOption OpenOption Path StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} symlinked?
  "True when `rel-path`, or any directory between `repo-root` and it, is a
   symbolic link. Each component is checked with `Files/isSymbolicLink`,
   which reads the link itself and does not follow it. `repo-root` itself
   is not checked: a repo may sit under a linked directory, such as /tmp
   on macOS."
  [repo-root rel-path]
  (let [root  (.toPath (io/file (str repo-root)))
        names (iterator-seq (.iterator (.toPath (io/file (str rel-path)))))]
    (boolean (some #(Files/isSymbolicLink %)
                   (rest (reductions #(.resolve ^Path %1 ^Path %2) root names))))))

(def ^{:stratum 0} ^:private nofollow
  (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))

(def ^{:stratum 0} ^:private nofollow-write
  (into-array OpenOption [StandardOpenOption/WRITE StandardOpenOption/TRUNCATE_EXISTING
                          LinkOption/NOFOLLOW_LINKS]))

(defn- ^{:stratum 0} in-place?
  "True when `rel-path` under `repo-root` resolves to where it sits: its
   real path is the repo root's real path joined with `rel-path`. A link
   at the file, or at any directory between the root and it, makes the two
   differ. Throws as `toRealPath` does, for example for a missing file."
  [repo-root rel-path]
  (let [no-opts  (make-array LinkOption 0)
        expected (.resolve (.toRealPath (.toPath (io/file (str repo-root))) no-opts) (str rel-path))]
    (= expected (.toRealPath expected no-opts))))

(defn- ^{:stratum 0} final-link-error?
  "True when `e` is the error an open with NOFOLLOW_LINKS raises because the
   path's last component is a symbolic link (ELOOP). JDK 21 and Babashka
   raise a plain `IOException`, not a `FileSystemException`, so the match
   is on the system's ELOOP text."
  [^IOException e]
  (boolean (re-find #"ELOOP|Too many levels of symbolic links" (str (.getMessage e)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-nofollow
  "The UTF-8 text of the file at `path` (a String or java.io.File), opened
   without following a final link."
  [path]
  (with-open [in (Files/newInputStream (.toPath (io/file path)) nofollow)]
    (slurp in :encoding "UTF-8")))

(defn- ^{:stratum 1} write-nofollow!
  "Replace the contents of existing file `path` with `text`, opened without
   following a final link. The file keeps its mode."
  [path text]
  (Files/write (.toPath (io/file path)) (.getBytes ^String text "UTF-8") nofollow-write))

;------------------------------------------------------------------------------ Layer 2

;; The recheck and the open are two steps: a directory above the file swapped
;; for a link between them is still followed, since the JVM has no `openat`.
;; rule 211: plain try, as compliance-scanner has no slingshot. Only the
;; final-link error becomes data; any other I/O error is rethrown.
(defn ^{:stratum 2} read-in-repo
  "The UTF-8 text of `rel-path` under `repo-root`, or `:linked` when the
   file, or a directory between the root and it, is now a symbolic link,
   so it is not read: its real path is not where it sits, or the open,
   which does not follow a final link, fails on one. Any other I/O error,
   such as a missing file, is thrown."
  [repo-root rel-path]
  (if-not (in-place? repo-root rel-path)
    :linked
    (try
      (read-nofollow (io/file (str repo-root) (str rel-path)))
      (catch IOException e
        (if (final-link-error? e) :linked (throw e))))))

(defn ^{:stratum 2} write-in-repo!
  "Replace the contents of existing file `rel-path` under `repo-root` with
   `text`, after the same recheck as `read-in-repo`. Returns nil, or
   `:linked`, writing nothing, when the file or a directory above it is now
   a symbolic link. Any other I/O error is thrown."
  [repo-root rel-path text]
  (if-not (in-place? repo-root rel-path)
    :linked
    (try
      (write-nofollow! (io/file (str repo-root) (str rel-path)) text)
      nil
      (catch IOException e
        (if (final-link-error? e) :linked (throw e))))))
