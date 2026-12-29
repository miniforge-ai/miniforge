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
   anything is made there; `check-made-dir` then checks the entry made in
   it, without following a link. The rule is a predicate over
   `{:uid :mode}` rows, the `unix:uid` and `unix:mode` attributes, against
   this process's uid from `process-uid`; its callers turn the outcome
   into their own refusal."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file Files LinkOption Path)
   (java.util.concurrent TimeUnit)))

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

(def ^{:stratum 0} id-timeout-ms
  "How long `process-uid` waits for `id-program` to exit."
  5000)

(defn ^{:stratum 0} unix-view?
  "True when `path`'s file system gives the `unix` attributes."
  [^Path path]
  (contains? (.supportedFileAttributeViews (.getFileSystem path)) "unix"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} process-uid
  "This process's effective uid, as `id-program -u` prints it, run with
   an empty environment, or nil when that program is not executable here,
   has not exited within `id-timeout-ms`, exits non-zero or prints no
   number. When it has not exited in time, or the calling thread is
   interrupted while it runs, it is stopped; after an interrupt the
   thread's interrupt flag is set again."
  []
  (when (.canExecute (io/file id-program))
    (let [pb (doto (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String [id-program "-u"]))
               (.redirectErrorStream true))
          _  (.clear (.environment pb))
          p  (.start pb)]
      (.close (.getOutputStream p))
      (with-open [out (.getInputStream p)]
        (try+
          (if (.waitFor p id-timeout-ms TimeUnit/MILLISECONDS)
            (when (zero? (.exitValue p))
              (parse-long (str/trim (slurp out))))
            (do (.destroyForcibly p) nil))
          (catch InterruptedException _
            (.destroyForcibly p)
            (.interrupt (Thread/currentThread))
            nil))))))

(defn ^{:stratum 1} trusted?
  "True when only uid `own` and root can change the directory `row`
   describes: uid 0 or `own` owns it, and neither its group nor other
   users may write it unless its sticky bit is set."
  [own {:keys [uid mode]}]
  (and (or (zero? uid) (= own uid))
       (or (zero? (bit-and mode group-or-other-write))
           (pos? (bit-and mode sticky-bit)))))

(defn ^{:stratum 1} dir-row
  "`{:path :uid :mode :dir?}` of the entry at `path`, read in one call
   without following a link: `:dir?` is false for a link."
  [^Path path]
  (let [attrs (Files/readAttributes path "unix:uid,mode,isDirectory" no-follow)]
    {:path (str path)
     :uid  (get attrs "uid")
     :mode (get attrs "mode")
     :dir? (boolean (get attrs "isDirectory"))}))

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
  "Checks `made`, the entry this process, as uid `own`, has just made in
   the `:real` path of a root that `check-root` passed. It reads the entry
   itself, never following a link, and never resolves its path, so `made`
   is its real path: `{:status :trusted}` when it is a directory that
   `own` owns and that neither its group nor other users may write,
   else `{:status :not-own-dir :row row}`. An I/O failure throws.
   `trusted?`'s sticky exception does not apply here. In the root and the
   directories above it, the sticky bit keeps other users from renaming
   or deleting this process's entry, and this check reads that entry
   afterwards. In the directory made, a user who may write it could add
   entries while the program files are written, and the sticky bit does
   not stop that."
  [^Path made own]
  (let [row (dir-row made)]
    (if (and (:dir? row) (= own (:uid row)) (zero? (bit-and (:mode row) group-or-other-write)))
      {:status :trusted}
      {:status :not-own-dir :row row})))
