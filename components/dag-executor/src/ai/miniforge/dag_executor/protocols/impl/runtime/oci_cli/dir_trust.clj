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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust
  "Whether a directory this process made, under a temporary root, can be
   changed by a user other than its own and root: through the directory
   itself or any directory above its real path. The rule is a predicate
   over `{:uid :mode}` rows, the `unix:uid` and `unix:mode` attributes,
   and the reader gives the rows; its callers turn the outcome into their
   own refusal."
  (:import
   (java.nio.file Files LinkOption Path)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sticky-bit
  "The mode bit that keeps users other than an entry's owner and the
   directory's from renaming or deleting that entry."
  01000)

(def ^{:stratum 0} group-or-other-write
  "The mode bits that let the group or other users write a directory."
  0022)

(def ^{:stratum 0} no-follow
  "Link options that read a symbolic link's own attributes."
  (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(defn ^{:stratum 0} unix-view?
  "True when `path`'s file system gives the `unix` attributes."
  [^Path path]
  (contains? (.supportedFileAttributeViews (.getFileSystem path)) "unix"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} trusted?
  "True when only uid `own` and root can change the directory `row`
   describes: uid 0 or `own` owns it, and neither its group nor other
   users may write it unless its sticky bit is set."
  [own {:keys [uid mode]}]
  (and (or (zero? uid) (= own uid))
       (or (zero? (bit-and mode group-or-other-write))
           (pos? (bit-and mode sticky-bit)))))

(defn ^{:stratum 1} dir-row
  "`{:path :uid :mode}` of the directory `path`, not following a link."
  [^Path path]
  {:path (str path)
   :uid  (Files/getAttribute path "unix:uid" no-follow)
   :mode (Files/getAttribute path "unix:mode" no-follow)})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-made-dir
  "Checks `dir`, a directory this process has just made, against the uid
   that owns it, which is this process's:
   `{:status :trusted :real path}` when its real path and every directory
   above it, the file system's root included, pass `trusted?`;
   `{:status :untrusted :row row}` with the first that does not, from
   `dir` up; or `{:status :unchecked}` on a file system with no `unix`
   attributes, which gives no owner or mode to check. An I/O failure
   throws."
  [^Path dir]
  (if-not (unix-view? dir)
    {:status :unchecked}
    (let [real (.toRealPath dir (make-array LinkOption 0))
          rows (map dir-row (take-while some? (iterate #(.getParent ^Path %) real)))
          own  (:uid (first rows))]
      (if-let [row (first (remove (partial trusted? own) rows))]
        {:status :untrusted :row row}
        {:status :trusted :real real}))))
