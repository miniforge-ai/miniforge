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

   Layer 0: the per-component link check, a read that does not follow a
            final link"
  (:require [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption OpenOption Path]))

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-nofollow
  "The UTF-8 text of the file at `path` (a String or java.io.File), opened
   without following a final link: a link swapped in after `symlinked?`
   fails the open instead of being read through."
  [path]
  (with-open [in (Files/newInputStream (.toPath (io/file path)) nofollow)]
    (slurp in :encoding "UTF-8")))
