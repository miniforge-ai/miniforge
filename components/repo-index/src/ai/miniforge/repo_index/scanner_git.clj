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
(ns ai.miniforge.repo-index.scanner-git
  "The blob entries of a repository's HEAD tree, from `git ls-tree`, for
   the scanner (`repo-index.scanner`), and the blobs' bytes, from `git
   cat-file --batch`, for the commit source."
  (:require [ai.miniforge.git-env.interface :as git-env]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.io BufferedInputStream BufferedOutputStream IOException InputStream OutputStream)
           (java.lang ProcessBuilder$Redirect)
           (java.nio.charset StandardCharsets)
           (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} process-env
  "This process's environment, which the scanner's git starts from. A
   function so tests can supply one."
  []
  (System/getenv))

(def ^{:stratum 0} no-fetch-env
  "Set for the commit source's git: a blob a partial clone does not hold
   is missing, and git fetches nothing from its promisor remote. Git older
   than 2.45 ignores the variable and can still fetch a blob the clone
   lacks, as the default scan's git can today."
  {"GIT_NO_LAZY_FETCH" "1"})

(def ^{:stratum 0} ^:private tree-sha-args
  "The git arguments that print HEAD's tree SHA."
  ["rev-parse" "HEAD^{tree}"])

(def ^{:stratum 0} ^:private max-header-bytes
  "The most bytes of a batch header line: an id, a type and a size."
  256)

(def ^{:stratum 0} ^:private reap-ms
  "How long `reap!` waits for a destroyed batch and its watcher, together."
  11000)

(defn- ^{:stratum 0} read-header
  "The next line IN gives, without its line feed, or nil at its end or
   past MAX-BYTES (`max-header-bytes`)."
  [^InputStream in max-bytes]
  (loop [out (java.io.ByteArrayOutputStream.)]
    (let [b (.read in)]
      (cond
        (= b 10) (String. (.toByteArray out) StandardCharsets/US_ASCII)
        (or (neg? b) (>= (.size out) (long max-bytes))) nil
        :else (do (.write out b) (recur out))))))

(defn- ^{:stratum 0} blob-size
  "The size HEADER gives for the blob ID, or nil when it names another
   object or kind, or says `missing`."
  [id header]
  (when-let [[_ sha size] (re-matches #"([0-9a-f]+) blob (\d+)" (str header))]
    (when (= id sha) (parse-long size))))

;; Parsing
(defn- ^{:stratum 0} parse-ls-tree-line
  "Parse one NUL-terminated record of `git ls-tree -r -z --long` output.
   Format: <mode> <type> <sha> <size>TAB<path>, the path as stored. Without
   -z git C-quotes an unusual name, `a\"b` as `\"a\\\"b\"`, and the quoted
   string can name another file on disk, such as a link the tree commits.
   Also :mode and :type: a blob needs a size in digits, a submodule's
   commit `-` (nil :size); anything else gives nil."
  [line]
  (when-let [m (re-find #"(?s)^(\d+)\s+(blob|commit)\s+([0-9a-f]+)\s+(\d+|-)\t(.+)\z" line)]
    (let [[_ mode type blob-sha size-str path] m]
      (when (= (= "commit" type) (= "-" size-str))
        {:path path
         :blob-sha blob-sha
         :size (parse-long size-str)
         :mode mode
         :type type}))))

;; Git commands
(defn- ^{:stratum 0} git-builder
  "A ProcessBuilder for git with ARGS in REPO-ROOT, from ENV as
   `run-git-command` describes, with EXTRA-ENV added."
  ^ProcessBuilder [repo-root args env extra-env]
  (let [pb (ProcessBuilder. ^java.util.List (into ["git" "--no-replace-objects"] args))]
    (.directory pb (io/file repo-root))
    (doto (.environment pb)
      (.clear)
      (.putAll (git-env/without-repository-env env))
      (.putAll ^java.util.Map extra-env))
    pb))

(defn- ^{:stratum 0} watch!
  "Start a thread that destroys PROC once READER, the thread reading its
   output, is interrupted: a pipe read does not see an interrupt. It
   checks every 50 ms and ends when DONE holds true."
  ^Thread [^Process proc ^Thread reader done]
  (doto (Thread. ^Runnable (fn watch-batch []
                             (loop []
                               (cond
                                 @done nil
                                 (.isInterrupted reader) (.destroyForcibly proc)
                                 :else (do (Thread/sleep 50) (recur))))))
    (.setName (str "repo-index-cat-file-watch-" (.pid proc)))
    (.setDaemon true)
    (.start)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reap!
  "Wait on this thread for the destroyed PROC to end, then for WATCHER,
   within `reap-ms` for both. An interrupt pending on entry, or one that
   ends a wait early, does not end the reap: the wait resumes with the time
   left, and the flag is set again at the end. Throws nothing, so the
   caller's value or throw comes through."
  [^Process proc ^Thread watcher]
  (let [deadline (+ (System/nanoTime) (* reap-ms 1000000))
        left-ms  (fn [] (max 0 (quot (- deadline (System/nanoTime)) 1000000)))]
    (loop [interrupts (if (Thread/interrupted) 1 0)]
      (let [woke? (try (.waitFor proc (left-ms) TimeUnit/MILLISECONDS)
                       (.join watcher (long (max 1 (left-ms))))
                       false
                       (catch InterruptedException _ true))]
        (cond
          (and woke? (pos? (left-ms))) (recur (inc interrupts))
          (or woke? (pos? interrupts)) (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 1} read-blob!
  "Ask the batch for ID on OUT and reduce its bytes from IN with RF.
   [result], or nil for no such blob, or bytes that end early or have no
   line feed after them. After a `reduced` RF the rest is read and dropped."
  [^OutputStream out ^InputStream in id rf]
  (.write out (.getBytes (str id "\n") StandardCharsets/US_ASCII))
  (.flush out)
  (when-let [size (blob-size id (read-header in max-header-bytes))]
    (let [buf (byte-array 8192)]
      (loop [left (long size) acc (rf)]
        (if (zero? left)
          (when (= 10 (.read in)) [(rf (unreduced acc))])
          (let [n (.read in buf 0 (int (min left 8192)))]
            (when (pos? n)
              (recur (- left n) (if (reduced? acc) acc (rf acc buf n))))))))))

(defn- ^{:stratum 1} run-git-command
  "Execute git with ARGS in repo-root and return trimmed stdout, or nil on
   failure.

   git starts from `process-env` without `git-env/repository-env-vars`
   (GIT_DIR, GIT_COMMON_DIR, GIT_REPLACE_REF_BASE and the rest), so it
   reads repo-root, not a repository an inherited variable names, as a
   git hook's environment does. `--no-replace-objects` comes before ARGS:
   git then reads the commits and trees the ids name, not the
   replacements a refs/replace ref gives them. EXTRA-ENV is added."
  [repo-root args extra-env]
  (try
    (let [pb  (git-builder repo-root args (process-env) extra-env)
          proc (.start pb)
          output (slurp (.getInputStream proc))
          exit-code (.waitFor proc)]
      (when (zero? exit-code)
        (str/trim output)))
    (catch Exception _
      nil)))

(defn ^{:stratum 1} start-batch
  "Start `git cat-file --batch` in REPO-ROOT as `run-git-command` starts
   git, with `no-fetch-env` and its error output dropped. A function so
   tests can see the process."
  ^Process [repo-root]
  (.start (doto (git-builder repo-root ["cat-file" "--batch"] (process-env) no-fetch-env)
            (.redirectError ProcessBuilder$Redirect/DISCARD))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-blobs!
  "Reduce each blob of IDS in REPO-ROOT with RF (`repo-index.blob-content`)
   through one `start-batch` process: the results in IDS's order, or nil
   when an id names no blob, its bytes do not match its size, git does not
   start, the thread is interrupted (the flag stays set), or an
   IOException is thrown, by the pipe or by RF. Any other throw from RF
   propagates. On every exit the process is destroyed and reaped and its
   `watch!` thread ends; the reap throws nothing (`reap!`)."
  [repo-root ids rf]
  (when-let [^Process proc (try (start-batch repo-root) (catch IOException _ nil))]
    (let [done    (atom false)
          watcher (watch! proc (Thread/currentThread) done)
          out     (BufferedOutputStream. (.getOutputStream proc))
          in      (BufferedInputStream. (.getInputStream proc))]
      (try
        (loop [ids (seq ids) results (transient [])]
          (cond
            (.isInterrupted (Thread/currentThread)) nil
            (nil? ids) (persistent! results)
            :else (when-let [[result] (read-blob! out in (first ids) rf)]
                    (recur (next ids) (conj! results result)))))
        (catch IOException _ nil)
        (finally
          (reset! done true)
          (.destroyForcibly proc)
          (reap! proc watcher))))))

(defn ^{:stratum 2} blob-entries
  "The blob entries of TREE in repo-root, each {:path :blob-sha :size :mode :type}
   (`git ls-tree -r -z --long TREE`), or nil when git fails. The scan
   passes the id `tree-sha` read, so the files it lists come from the
   tree it records, even when HEAD moves between the two commands."
  [repo-root tree]
  (when-let [output (run-git-command repo-root ["ls-tree" "-r" "-z" "--long" tree] {})]
    (filterv #(= "blob" (:type %)) (keep parse-ls-tree-line (str/split output #"\u0000")))))

(defn ^{:stratum 2} tree-entries
  "`blob-entries` with submodules too, for the commit source, git run with
   EXTRA-ENV. Nil when git fails or prints a record `parse-ls-tree-line`
   does not read, such as the `BAD` size of a blob a partial clone lacks."
  [repo-root tree extra-env]
  (when-let [output (run-git-command repo-root ["ls-tree" "-r" "-z" "--long" tree] extra-env)]
    (let [records (remove empty? (str/split output #"\u0000"))
          entries (into [] (keep parse-ls-tree-line) records)]
      (when (= (count records) (count entries)) entries))))

(defn ^{:stratum 2} tree-sha
  "Get the tree SHA for HEAD, with git run with EXTRA-ENV, none by default."
  ([repo-root] (run-git-command repo-root tree-sha-args {}))
  ([repo-root extra-env] (run-git-command repo-root tree-sha-args extra-env)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (take 5 (blob-entries "." (tree-sha ".")))
  (tree-sha ".")
  :leave-this-here)
