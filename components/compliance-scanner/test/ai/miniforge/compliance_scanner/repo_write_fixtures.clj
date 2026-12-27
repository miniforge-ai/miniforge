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
(ns ai.miniforge.compliance-scanner.repo-write-fixtures
  "A temp directory holding `repo/`, with one file to fix, and `outside/`,
   which the tests' links reach, for the tests of writes into a scanned
   repo. Every link a test makes points into this directory. A test that
   puts a FIFO there runs under `within-deadline`."
  (:require [clojure.java.io :as io])
  (:import [java.io IOException]
           [java.nio.channels FileChannel]
           [java.nio.file FileVisitOption Files LinkOption OpenOption Path StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} source
  "The content of `repo/regular.clj`, with one violation of rule 210."
  "(ns x)\n(defn t [m] (or (:timeout m) 5000))\n")

(defn ^{:stratum 0} link!
  "Make `rel` under `repo` a symbolic link to `target`, creating the
   directories above it."
  [repo rel target]
  (let [link     (.toPath (io/file repo rel))
        no-attrs (make-array FileAttribute 0)]
    (Files/createDirectories (.getParent link) no-attrs)
    (Files/createSymbolicLink link (.toPath (io/file target)) no-attrs)))

(defn ^{:stratum 0} link-target
  "The fixture path a link of `kind` points at: `outside` itself for
   `:dir`, the file in it for `:file`."
  [outside kind]
  (if (= :dir kind) outside (io/file outside "target.md")))

(defn ^{:stratum 0} fifo!
  "Make `rel` under `repo` a FIFO with `mkfifo`. False where there is no
   `mkfifo`, as on Windows, so the test can be skipped."
  [repo rel]
  (try
    (zero? (.waitFor (.start (ProcessBuilder. ^java.util.List ["mkfifo" (str (io/file repo rel))]))))
    (catch IOException _ false)))

(defn ^{:stratum 0} search-enforced?
  "Whether taking search permission off a directory under `dir` keeps a
   file in it from being stat'd, as it does for a user who is not root."
  [dir]
  (let [probe (doto (io/file dir "probe-dir") .mkdirs)
        file  (doto (io/file probe "f") (spit ""))]
    (.setExecutable probe false)
    (try (not (.exists file))
         (finally (.setExecutable probe true)))))

(defn- ^{:stratum 0} on-daemon
  "A promise of what `f` returns, called on a daemon thread, which does not
   keep the JVM up when it never returns."
  [f]
  (let [result (promise)]
    (.start (doto (Thread. ^Runnable #(deliver result (f))) (.setDaemon true)))
    result))

(defn- ^{:stratum 0} release!
  "Open the FIFO at `fifo` for reading and writing at once, which waits for
   nothing, so an open waiting at either end goes on, and delete it while
   it is open, so a later open of the path does not wait."
  [fifo]
  (with-open [_ (FileChannel/open (.toPath (io/file fifo))
                                  ^"[Ljava.nio.file.OpenOption;"
                                  (into-array OpenOption [StandardOpenOption/READ StandardOpenOption/WRITE]))]
    (Files/delete (.toPath (io/file fifo)))))

(defn- ^{:stratum 0} entry
  "`[<path> <bytes or nil>]` for `p`: nil for anything but a regular file,
   read without following a link."
  [^Path p]
  [(str p) (when (Files/isRegularFile p (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
             (vec (Files/readAllBytes p)))])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tree
  "Every path under `dir`, `dir` included, with the bytes of each regular
   file. Links are not followed."
  [dir]
  (with-open [paths (Files/walk (.toPath (io/file dir)) (make-array FileVisitOption 0))]
    (into (sorted-map) (map entry) (iterator-seq (.iterator paths)))))

(defn ^{:stratum 1} within-deadline
  "What `f` returns, or `::blocked` when it has not returned within 10
   seconds, as when it opened the FIFO at `fifo`. The FIFO is then released
   (`release!`) and `f` given 10 more seconds to end, so a regression fails
   its test and neither hangs the run nor leaves `f`'s redefinitions in
   place for the next test."
  [fifo f]
  (let [result (on-daemon f)
        r      (deref result 10000 ::blocked)]
    (when (= ::blocked r)
      (release! fifo)
      (deref result 10000 nil))
    r))

(defn ^{:stratum 1} with-fixture
  "Call `f` with `{:base <path> :repo <path> :outside <path>}`: `repo`
   holds regular.clj and `outside` holds target.md. The tree is deleted
   without following links."
  [f]
  (let [base    (Files/createTempDirectory "cs-repo-write" (make-array FileAttribute 0))
        repo    (.toFile (.resolve base "repo"))
        outside (.toFile (.resolve base "outside"))]
    (try
      (.mkdirs repo)
      (.mkdirs outside)
      (spit (io/file repo "regular.clj") source)
      (spit (io/file outside "target.md") "outside\n")
      (f {:base (str base) :repo (str repo) :outside (str outside)})
      (finally
        (with-open [paths (Files/walk base (make-array FileVisitOption 0))]
          (run! #(Files/deleteIfExists %) (reverse (vec (iterator-seq (.iterator paths))))))))))
