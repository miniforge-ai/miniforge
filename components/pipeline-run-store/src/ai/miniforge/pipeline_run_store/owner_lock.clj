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
(ns ai.miniforge.pipeline-run-store.owner-lock
  "The lock a process holds on a run for as long as it runs it: a file lock
   on `<dir>/<run-id>.lock`, which the operating system releases when the
   process dies. Whoever asks while it is held is refused at once.

   This JVM opens a lock file only when it does not hold that lock already:
   closing any channel on a file drops the process's POSIX locks on it, so a
   second, refused claim would release the first. Lock files stay, so a
   lock is always on the file its path names. Plain try: this component has
   no slingshot dependency (rule 211)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pipeline-run-store.messages :as msg]
   [clojure.java.io :as io])
  (:import
   [java.io File]
   [java.nio.channels FileChannel]
   [java.nio.file Files LinkOption OpenOption StandardOpenOption]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0 :private true :doc "The lock files this JVM holds, by canonical path."}
  held-paths
  (atom #{}))

(def ^{:stratum 0 :private true} open-options
  "How a lock file opens. A symbolic link in its place is refused, so a
   lock never lands outside its directory."
  (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS]))

(defn- ^{:stratum 0} owned [run-id path]
  (anomaly/anomaly :conflict
                   (msg/t :store/run-owned {:run run-id})
                   {:refusal/reason :store/run-owned :run/id run-id :lock/path path}))

(defn- ^{:stratum 0} lock-failed [run-id path e]
  (anomaly/exception-anomaly :unavailable
                             (msg/t :store/lock-failed {:run run-id :error (or (ex-message e) (str (class e)))})
                             {:refusal/reason :store/lock-failed :run/id run-id :lock/path path}
                             e))

(defn- ^{:stratum 0} private-directories!
  "Create `dir` and the parents it lacks, for their owner only where the
   file system has such permissions: a run's state can hold what its source
   said."
  [^File dir]
  (let [path   (.toPath (.getAbsoluteFile dir))
        posix? (contains? (set (.supportedFileAttributeViews (.getFileSystem path))) "posix")
        attrs  (when posix?
                 [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rwx------"))])]
    (Files/createDirectories path (into-array FileAttribute attrs))))

(defn ^{:stratum 0} while-held
  "`(f)`, during which no other thread can release `lock`, or
   `(otherwise)` when it has been released already."
  [{:lock/keys [^FileChannel channel]} f otherwise]
  (locking channel
    (if (.isOpen channel) (f) (otherwise))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reserve!
  "True when this JVM did not hold `path` and now has it reserved."
  [path]
  (let [[before _] (swap-vals! held-paths conj path)]
    (not (contains? before path))))

(defn- ^{:stratum 1} lock-file!
  "Open the file at `path` and lock it: {:lock/path :lock/channel}, or an
   anomaly when another process has it locked."
  [run-id path]
  (let [channel (FileChannel/open (.toPath (io/file path)) open-options)]
    (try
      (if (.tryLock channel)
        {:lock/path path :lock/channel channel}
        (do (.close channel)
            (owned run-id path)))
      (catch Exception e
        (.close channel)
        (throw e)))))

(defn ^{:stratum 1} release!
  "Give up `lock`, so that another process, or this one, can claim the run.
   A second release does nothing: the path may be held again by then."
  [{:lock/keys [path ^FileChannel channel]}]
  (locking channel
    (when (.isOpen channel)
      (.close channel)
      (swap! held-paths disj path)))
  nil)

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} claim!
  "The lock on run `run-id` under directory `dir`, created when it is
   missing. Returns a `:conflict` anomaly when a process holds it, this one
   included, or an `:unavailable` one when the file cannot be locked."
  [^File dir run-id]
  (try
    (private-directories! dir)
    (let [path (str (io/file (.getCanonicalFile dir) (str run-id ".lock")))]
      (if (reserve! path)
        (let [lock (try
                     (lock-file! run-id path)
                     (catch Exception e
                       (lock-failed run-id path e)))]
          (when (anomaly/anomaly? lock)
            (swap! held-paths disj path))
          lock)
        (owned run-id path)))
    (catch Exception e
      (lock-failed run-id (str dir) e))))

(comment
  (claim! (io/file "/tmp/owners") (random-uuid)))
