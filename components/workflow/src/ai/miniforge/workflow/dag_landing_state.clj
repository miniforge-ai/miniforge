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
(ns ai.miniforge.workflow.dag-landing-state
  "What a path a landing writes holds, read and written without following
   a link, for `dag-landing-snapshot`."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio ByteBuffer)
   (java.nio.channels Channels)
   (java.nio.file Files LinkOption NoSuchFileException Path StandardOpenOption)
   (java.nio.file.attribute BasicFileAttributes FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} owner-only-file
  "The permissions a restored file is made with, before its own are set."
  "rw-------")

(def ^{:stratum 0} owner-only-dir
  "The permissions a restored directory is made with, before
   `dag-landing-snapshot/restore!` sets its own."
  "rwx------")

(defn ^{:stratum 0} kind-of
  "FILE's kind, read without following a link: :link, :file, :dir,
   :other or :absent. It reads no file's bytes. Only a path that is not
   there is :absent: a read that fails otherwise, as beneath a directory
   that cannot be searched, throws its IOException."
  [file]
  (try+
    (let [^BasicFileAttributes attrs (Files/readAttributes ^Path (fs/path file) BasicFileAttributes
                                                           ^"[Ljava.nio.file.LinkOption;"
                                                           (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))]
      (cond
        (.isSymbolicLink attrs) :link
        (.isRegularFile attrs)  :file
        (.isDirectory attrs)    :dir
        :else                   :other))
    (catch NoSuchFileException _ :absent)))

(defn ^{:stratum 0} created-with
  "PERMISSIONS, a POSIX permission string, as the attributes a path is
   made with; none on Windows, which has none."
  ^"[Ljava.nio.file.attribute.FileAttribute;" [permissions]
  (into-array FileAttribute (when-not (fs/windows?)
                              [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString permissions))])))

(defn ^{:stratum 0} permissions-of
  "FILE's POSIX permissions, read without following a link; nil on
   Windows, which has none."
  [file]
  (when-not (fs/windows?)
    (fs/posix-file-permissions file {:nofollow-links true})))

(defn ^{:stratum 0} ancestors-of
  "The directories above PATH, a path relative to the checkout in git's
   form, shallowest first: [\"a\" \"a/b\"] for \"a/b/c.txt\"."
  [path]
  (let [parts (str/split path #"/")]
    (mapv #(str/join "/" (subvec parts 0 %)) (range 1 (count parts)))))

(defn ^{:stratum 0} depth
  "How many names PATH, relative to the checkout in git's form, has."
  [path]
  (count (str/split path #"/")))

(defn ^{:stratum 0} uninterrupted
  "F's value, called with this thread's interrupt flag clear, and the flag
   set again afterwards when it was set on entry. The channel
   `write-new-file!` writes through closes when its thread is
   interrupted, so without this a landing an interrupt stopped could not
   write back the files it puts back."
  [f]
  (let [interrupted? (Thread/interrupted)]
    (try (f)
         (finally (when interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} own-state
  "What FILE holds now, without following a link: `{:kind :file :bytes
   :permissions}`, `{:kind :link :target}`, `{:kind :dir :permissions}`,
   `{:kind :absent}`, or `{:kind :other}` for anything else. The bytes
   are a ByteBuffer, so two states with the same content are equal. A
   link's target is the Path read from it, not a string, so it is
   written back as read, byte for byte, when it is not UTF-8.
   Throws an IOException when a read fails."
  [file]
  (let [kind (kind-of file)]
    (case kind
      :link {:kind :link :target (fs/read-link file)}
      :file {:kind        :file
             :bytes       (ByteBuffer/wrap (fs/read-all-bytes file))
             :permissions (permissions-of file)}
      :dir  {:kind :dir :permissions (permissions-of file)}
      {:kind kind})))

(defn ^{:stratum 1} write-new-file!
  "Make FILE, where nothing is now, holding BYTES, a ByteBuffer. It is
   made with only its owner's permissions (`owner-only-file`) and
   written through the channel that made it, so no other user can read
   it before its own permissions are set. Throws a
   FileAlreadyExistsException when something is at FILE by then, a link
   included, and writes over nothing."
  [file ^ByteBuffer bytes]
  (with-open [channel (Files/newByteChannel ^Path (fs/path file)
                                            ^java.util.Set #{StandardOpenOption/CREATE_NEW StandardOpenOption/WRITE}
                                            (created-with owner-only-file))
              out     (Channels/newOutputStream channel)]
    (.write out (.array bytes))))

(defn ^{:stratum 1} blocking-ancestor
  "The kind of the shallowest directory above PATH, under ROOT, that is
   not a real directory, :link or another kind; nil when each one is.
   Each is checked in turn, from the shallowest, and none past the
   first that is not."
  [root path]
  (some #(let [kind (kind-of (fs/path root %))] (when (not= :dir kind) kind))
        (ancestors-of path)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write-state!
  "Put STATE, an `own-state`, at FILE, where nothing is now: a file with
   its bytes and then its permissions (`write-new-file!`), a link, or a
   directory made with only its owner's permissions (`owner-only-dir`),
   whose own `dag-landing-snapshot/restore!` sets once what is under it
   is back. Nothing for any other state. Each throws an IOException when
   something is at FILE by then, a link included, so nothing is written
   over or through one."
  [file {:keys [kind bytes permissions target]}]
  (case kind
    :file (do (write-new-file! file bytes)
              (some->> permissions (fs/set-posix-file-permissions file)))
    :link (fs/create-sym-link file target)
    :dir  (Files/createDirectory ^Path (fs/path file) (created-with owner-only-dir))
    nil))

(defn ^{:stratum 2} path-state
  "What PATH, relative to ROOT, holds now (`own-state`), read only through
   real directories: `{:kind :beyond-link}` when a directory above it in
   the checkout is a link, `{:kind :absent}` when one is missing or is
   not a directory, and `{:kind :unreadable}` when a read fails, its own
   or one of a directory above it."
  [root path]
  (try+
    (case (blocking-ancestor root path)
      :link {:kind :beyond-link}
      nil   (own-state (fs/path root path))
      {:kind :absent})
    (catch java.io.IOException _ {:kind :unreadable})))

(comment ::dag-landing-state)
