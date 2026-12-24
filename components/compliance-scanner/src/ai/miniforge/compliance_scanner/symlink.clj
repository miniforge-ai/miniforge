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

   Layer 0: the per-component link check, the check for a path that
            leaves the root, the real-path recheck, the check for a path
            that is not a regular file, the check for a file where a
            directory should be, the error an open raises on a final link,
            the anomalies a read or write returns
   Layer 1: two reads and two writes that do not follow a final link; the
            refusal of a path to be created; the anomaly for an I/O error
   Layer 2: the recheck and a read or write together, for a file under a
            repo root"
  (:require [ai.miniforge.anomaly.interface         :as anomaly]
            [ai.miniforge.compliance-scanner.messages :as msg]
            [clojure.java.io                          :as io])
  (:import [java.io IOException]
           [java.nio ByteBuffer]
           [java.nio.charset CharacterCodingException CodingErrorAction StandardCharsets]
           [java.nio.file Files LinkOption OpenOption Path StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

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

(def ^{:stratum 0} ^:private nofollow-create
  (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE
                          StandardOpenOption/TRUNCATE_EXISTING LinkOption/NOFOLLOW_LINKS]))

(defn- ^{:stratum 0} leaves-root?
  "True when `rel-path` is absolute or has a `..` component, so it can name
   a place outside the root with no link on the way."
  [rel-path]
  (let [path (.toPath (io/file (str rel-path)))]
    (or (.isAbsolute path)
        (boolean (some #(= ".." (str %)) (iterator-seq (.iterator path)))))))

(defn ^{:stratum 0} under-a-file?
  "True when a directory on `rel-path` under `repo-root` is a regular file,
   as `docs` can be, so nothing can be at `rel-path`. A stat that fails is
   not a file, so a path that cannot be read is not taken as empty."
  [repo-root rel-path]
  (let [parent (.getParentFile (io/file (str rel-path)))
        dirs   (take-while some? (iterate #(.getParentFile ^java.io.File %) parent))]
    (boolean (some #(.isFile (io/file (str repo-root) (str %))) dirs))))

(defn- ^{:stratum 0} in-place?
  "True when `rel-path` under `repo-root` resolves to where it sits: its
   real path is the repo root's real path joined with `rel-path`. A link
   at the file, or at any directory between the root and it, makes the two
   differ. Throws as `toRealPath` does, for example for a missing file."
  [repo-root rel-path]
  (let [no-opts  (make-array LinkOption 0)
        expected (.resolve (.toRealPath (.toPath (io/file (str repo-root))) no-opts) (str rel-path))]
    (= expected (.toRealPath expected no-opts))))

(defn- ^{:stratum 0} irregular?
  "True when `rel-path` under `repo-root` exists and is neither a regular
   file nor a symbolic link, as a directory or a FIFO is. No check follows
   a final link; a link is left to the link checks. An open of a FIFO waits
   for its other end, so the scanner opens nothing this is true of."
  [repo-root rel-path]
  (let [path (.toPath (io/file (str repo-root) (str rel-path)))
        opts (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (and (Files/exists path opts) (not (Files/isRegularFile path opts)) (not (Files/isSymbolicLink path)))))

(defn- ^{:stratum 0} final-link-error?
  "True when `e` is the error an open with NOFOLLOW_LINKS raises because the
   path's last component is a symbolic link (ELOOP). JDK 21 and Babashka
   raise a plain `IOException`, not a `FileSystemException`, so the match
   is on the system's ELOOP text."
  [^IOException e]
  (boolean (re-find #"ELOOP|Too many levels of symbolic links" (str (.getMessage e)))))

(defn ^{:stratum 0} refusal
  "The `:invalid-input` anomaly for `file`, which is, or sits under, a
   symbolic link and so is not read or written. Its message is the
   execute phase's, the one caller that shows it, for a patched file and
   for a rule's PR doc."
  [file]
  (anomaly/anomaly :invalid-input
                   (msg/t :execute/symlink-refused {:file file})
                   {:file file :reason :symlink}))

(defn- ^{:stratum 0} outside-refusal
  "The `:invalid-input` anomaly for `file`, whose path leaves the repo root
   (`leaves-root?`), so it is not written."
  [file]
  (anomaly/anomaly :invalid-input
                   (msg/t :execute/outside-repo-refused {:file file})
                   {:file file :reason :outside-repo}))

(defn- ^{:stratum 0} not-regular-refusal
  "The `:invalid-input` anomaly for `file`, which is not a regular file
   (`irregular?`), so it is not opened."
  [file]
  (anomaly/anomaly :invalid-input
                   (msg/t :file/not-regular {:file file})
                   {:file file :reason :not-regular}))

(defn- ^{:stratum 0} io-fault
  "The `:fault` anomaly for I/O error `e` on `file`, one that is not a link."
  [file ^IOException e]
  (anomaly/anomaly :fault
                   (msg/t :file/io-failed {:file file :error (str (.getMessage e))})
                   {:file file :reason :io-error :exception (.getName (class e))}))

(defn- ^{:stratum 0} not-utf8-fault
  "The `:fault` anomaly for `file`, whose bytes are not UTF-8, so it is not
   read to be written back: the text would not hold those bytes."
  [file]
  (anomaly/anomaly :fault (msg/t :file/not-utf8 {:file file}) {:file file :reason :not-utf8}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-nofollow
  "The UTF-8 text of the file at `path` (a String or java.io.File), opened
   without following a final link. Bytes that are not UTF-8 are replaced."
  [path]
  (with-open [in (Files/newInputStream (.toPath (io/file path)) nofollow)]
    (slurp in :encoding "UTF-8")))

(defn- ^{:stratum 1} read-exact-nofollow
  "As `read-nofollow`, but bytes that are not UTF-8 throw a
   `CharacterCodingException`, an `IOException`, so the text, written
   back, gives the bytes it was read from."
  [path]
  (with-open [in (Files/newInputStream (.toPath (io/file path)) nofollow)]
    (str (.decode (-> StandardCharsets/UTF_8 .newDecoder
                      (.onMalformedInput CodingErrorAction/REPORT)
                      (.onUnmappableCharacter CodingErrorAction/REPORT))
                  (ByteBuffer/wrap (.readAllBytes in))))))

(defn- ^{:stratum 1} write-nofollow!
  "Replace the contents of existing file `path` with `text`, opened without
   following a final link. The file keeps its mode. Returns nil."
  [path text]
  (Files/write (.toPath (io/file path)) (.getBytes ^String text "UTF-8") nofollow-write)
  nil)

(defn- ^{:stratum 1} create-nofollow!
  "Write `text` to the file at `path`, created when absent, opened without
   following a final link."
  [path text]
  (Files/write (.toPath (io/file path)) (.getBytes ^String text "UTF-8") nofollow-create))

(defn ^{:stratum 1} create-refusal
  "The anomaly when `rel-path` under `repo-root` may not be created: the
   `outside-refusal` when it leaves the root, the `refusal` when it, or a
   directory between the root and it, is a symbolic link, the
   `not-regular-refusal` when it is there and is not a regular file. Nil
   otherwise."
  [repo-root rel-path]
  (cond
    (leaves-root? rel-path)         (outside-refusal rel-path)
    (symlinked? repo-root rel-path) (refusal rel-path)
    (irregular? repo-root rel-path) (not-regular-refusal rel-path)))

(defn- ^{:stratum 1} io-anomaly
  "The anomaly for I/O error `e` on `rel-path` under `repo-root`: the
   `refusal` when the open failed on a final link, or when the path holds a
   link, such as a dangling one `toRealPath` cannot resolve; the
   `not-utf8-fault` for bytes an exact read could not decode; the
   `io-fault` otherwise."
  [repo-root rel-path e]
  (cond
    (or (final-link-error? e) (symlinked? repo-root rel-path)) (refusal rel-path)
    (instance? CharacterCodingException e)                     (not-utf8-fault rel-path)
    :else                                                      (io-fault rel-path e)))

;------------------------------------------------------------------------------ Layer 2

;; The recheck and the open are two steps: a directory above the file swapped
;; for a link between them is still followed, since the JVM has no `openat`.
;; rule 211: plain try, as compliance-scanner has no slingshot. Every I/O
;; error becomes an anomaly: a refusal for a link, a fault otherwise.
(defn ^{:stratum 2} read-in-repo
  "The UTF-8 text of `rel-path` under `repo-root`, or an anomaly. It is the
   `refusal` when the file, or a directory between the root and it, is now
   a symbolic link, so it is not read: its real path is not where it sits,
   or cannot be found through a dangling link, or the open, which does not
   follow a final link, fails on one. Any other I/O error, such as a missing
   file, gives a `:fault`. A path that is not a regular file, such as a
   FIFO, whose open would wait, is the `not-regular-refusal` and is not
   opened. Bytes that are not UTF-8 are replaced, which suits a read whose
   text is not written back, such as a scan."
  [repo-root rel-path]
  (try
    (cond
      (not (in-place? repo-root rel-path)) (refusal rel-path)
      (irregular? repo-root rel-path)      (not-regular-refusal rel-path)
      :else                                (read-nofollow (io/file (str repo-root) (str rel-path))))
    (catch IOException e
      (io-anomaly repo-root rel-path e))))

(defn ^{:stratum 2} read-exact-in-repo
  "As `read-in-repo`, for text that is written back: bytes that are not
   UTF-8 give the `:fault` with `{:reason :not-utf8}`, as replacing them
   would change the file."
  [repo-root rel-path]
  (try
    (cond
      (not (in-place? repo-root rel-path)) (refusal rel-path)
      (irregular? repo-root rel-path)      (not-regular-refusal rel-path)
      :else                                (read-exact-nofollow (io/file (str repo-root) (str rel-path))))
    (catch IOException e
      (io-anomaly repo-root rel-path e))))

(defn ^{:stratum 2} write-in-repo!
  "Replace the contents of existing file `rel-path` under `repo-root` with
   `text`, after the same recheck as `read-in-repo`. Returns nil, or the
   same anomalies as `read-in-repo`; a refused file is not written."
  [repo-root rel-path text]
  (try
    (cond
      (not (in-place? repo-root rel-path)) (refusal rel-path)
      (irregular? repo-root rel-path)      (not-regular-refusal rel-path)
      :else                                (write-nofollow! (io/file (str repo-root) (str rel-path)) text))
    (catch IOException e
      (io-anomaly repo-root rel-path e))))

(defn ^{:stratum 2} create-in-repo!
  "Write `text` to `rel-path` under `repo-root`, creating the file and the
   directories above it as needed. Returns nil, or an anomaly when the file
   is not written. Before any directory is made (`create-refusal`):
   - the `:invalid-input` one with `{:reason :outside-repo}` when `rel-path`
     is absolute or has a `..` component;
   - the `refusal` when `rel-path`, or a directory between the root and it,
     is a symbolic link, since making the directories would follow it.
   As it writes, the `refusal` again when the file's directory, once made,
   is not where it sits under the root's real path, or when the open, which
   does not follow a final link, fails on one: a link put in place after
   the first check. Any other I/O error gives a `:fault`."
  [repo-root rel-path text]
  (if-let [refused (create-refusal repo-root rel-path)]
    refused
    (try
      (let [dir (str (.getParent (io/file (str rel-path))))]
        (Files/createDirectories (.toPath (io/file (str repo-root) dir)) (make-array FileAttribute 0))
        (if (in-place? repo-root dir)
          (do (create-nofollow! (io/file (str repo-root) (str rel-path)) text) nil)
          (refusal rel-path)))
      (catch IOException e
        (io-anomaly repo-root rel-path e)))))
