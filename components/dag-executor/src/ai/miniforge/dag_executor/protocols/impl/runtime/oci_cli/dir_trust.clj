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
  "Whether a directory this process makes under a temporary root can be
   changed by a user other than this process's and root. `check-root`
   checks the root's real path and every directory above it before
   anything is made there, against this process's uid from `process-uid`;
   `check-made-dir` then checks the directory made and every directory
   above its real path. The rule is a predicate over `{:uid :mode}` rows,
   the `unix:uid` and `unix:mode` attributes; its callers turn the outcome
   into their own refusal."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str])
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

(def ^{:stratum 0} id-program
  "The program `process-uid` runs, by absolute path, so PATH plays no
   part. java.base gives no uid, and this needs no class outside it, so
   the check loads under Babashka too."
  "/usr/bin/id")

(defn ^{:stratum 0} unix-view?
  "True when `path`'s file system gives the `unix` attributes."
  [^Path path]
  (contains? (.supportedFileAttributeViews (.getFileSystem path)) "unix"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} process-uid
  "This process's effective uid, as `id-program -u` prints it, or nil when
   that program is not executable here, exits non-zero or prints no
   number."
  []
  (when (.canExecute (io/file id-program))
    (let [{:keys [exit out]} (shell/sh id-program "-u")]
      (when (zero? exit)
        (parse-long (str/trim out))))))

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

(defn ^{:stratum 2} check-root
  "Checks `root`, the directory a directory is to be made in, before
   anything is made there:
   `{:status :trusted :real path :uid own}` when this process's uid `own`
   can be read and `root`'s real path and every directory above it, the
   file system's root included, pass `trusted?` for it;
   `{:status :untrusted :row row}` with the first that does not, from
   `root` up; `{:status :no-uid}` when `process-uid` gives none; or
   `{:status :unchecked}` on a file system with no `unix` attributes,
   which gives no owner or mode to check. Make the directory in `:real`,
   not `root`. An I/O failure throws."
  [^Path root]
  (if-not (unix-view? root)
    {:status :unchecked}
    (if-let [own (process-uid)]
      (let [real (.toRealPath root (make-array LinkOption 0))
            rows (map dir-row (take-while some? (iterate #(.getParent ^Path %) real)))]
        (if-let [row (first (remove (partial trusted? own) rows))]
          {:status :untrusted :row row}
          {:status :trusted :real real :uid own}))
      {:status :no-uid})))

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
