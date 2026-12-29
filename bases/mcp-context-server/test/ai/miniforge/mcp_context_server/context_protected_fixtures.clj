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
(ns ai.miniforge.mcp-context-server.context-protected-fixtures
  "A git worktree the context server writes to, for the tests of the paths
   its writes refuse, and the helpers they use."
  (:require [ai.miniforge.mcp-context-server.context-cache :as cache]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ^:dynamic *base*
  "The running test's directory. Its `repo` is the worktree."
  nil)

(defn ^{:stratum 0} no-attributes [] (make-array FileAttribute 0))

(defn ^{:stratum 0} git! [dir & args]
  (let [{:keys [exit err]} (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.com"
                                  "-c" "commit.gpgsign=false" (concat args [:dir (str dir)]))]
    (assert (zero? exit) err)))

(defn ^{:stratum 0} context-write [path]
  (cache/handle-context-write {"path" path "content" "planted"}))

(defn ^{:stratum 0} refused? [response]
  (and (:isError response)
       (str/includes? (get-in response [:content 0 :text]) "Refusing to write")))

(defn ^{:stratum 0} child-processes
  "This process's child processes, as process handles."
  []
  (->> (.children (java.lang.ProcessHandle/current)) .iterator iterator-seq vec))

(defn ^{:stratum 0} exited?
  "Whether PROCESS, a process handle, has exited within MS ms."
  [^java.lang.ProcessHandle process ms]
  (deref (.onExit process) ms nil)
  (not (.isAlive process)))

(defn ^{:stratum 0} serve!
  "Point the server's reads and writes at the worktree `dir`."
  [dir]
  (cache/reset-state!)
  (cache/set-workdir! (str dir))
  (swap! cache/cache-state assoc :source-root (str dir)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} file ^java.io.File [& names]
  (apply io/file *base* names))

(defn ^{:stratum 1} new-child-processes
  "The child processes not in BEFORE, a `child-processes` taken earlier,
   with ARG among their arguments. A child whose arguments Java cannot read
   is kept too, so a check of the processes found cannot pass with no git
   in the list."
  [arg before]
  (let [old (set (map #(.pid ^java.lang.ProcessHandle %) before))]
    (filterv (fn [^java.lang.ProcessHandle h]
               (and (not (old (.pid h)))
                    (let [args (.arguments (.info h))]
                      (or (not (.isPresent args)) (some #{arg} (.get args))))))
             (child-processes))))

(defn ^{:stratum 1} release-fifo!
  "Open FIFO for reading and writing, then close it, while PENDING, a
   future, is not done or one of PROCESSES has not exited, at most 20
   times. A git blocked opening the FIFO then reads end of file and exits
   by itself, so a test of code that never stops waiting on it, or that
   leaves it running, fails instead of hanging. Opening it this way does
   not block. Returns at once when nothing is left waiting."
  [fifo pending processes]
  (let [settled? (fn [ms]
                   (deref pending ms nil)
                   (and (future-done? pending) (every? #(exited? % ms) processes)))]
    (loop [tries 20]
      (when (and (pos? tries) (not (settled? 0)))
        (with-open [_ (java.io.RandomAccessFile. (str fifo) "rw")]
          (settled? 200))
        (settled? 1000)
        (recur (dec tries))))))

(defn ^{:stratum 1} with-repository [f]
  (let [base (.toFile (Files/createTempDirectory "context-protected-test-" (no-attributes)))
        repo (io/file base "repo")]
    (.mkdirs repo)
    (git! repo "init" "-q")
    (serve! repo)
    (try
      (binding [*base* base] (f))
      (finally
        (cache/reset-state!)
        (run! #(Files/deleteIfExists (.toPath ^java.io.File %))
              (reverse (tree-seq #(and (.isDirectory ^java.io.File %)
                                       (not (Files/isSymbolicLink (.toPath ^java.io.File %))))
                                 #(.listFiles ^java.io.File %) base)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} processes-during
  "Each process `new-child-processes` gives for ARG and BEFORE at any time
   while PENDING, a future, runs, until it is done or MS ms have passed,
   with a bounded deref of PENDING as the wait between looks. A process
   handle stays usable after its process exits, so a git that has exited
   by the end is still in the list."
  [arg before pending ms]
  (let [deadline (+ (System/nanoTime) (* 1000000 (long ms)))]
    (loop [seen {}]
      (let [done? (future-done? pending)
            seen  (into seen (map (juxt #(.pid ^java.lang.ProcessHandle %) identity)) (new-child-processes arg before))]
        (if (or done? (<= deadline (System/nanoTime)))
          (vec (vals seen))
          (do (deref pending 5 nil) (recur seen)))))))

(defn ^{:stratum 2} content
  "The text of `path` in the worktree, or nil when it is not a file."
  [path]
  (let [f (file "repo" path)]
    (when (.isFile f) (slurp f))))

(defn ^{:stratum 2} link!
  "Make `link` in the worktree a symbolic link to `target`."
  [link target]
  (io/make-parents (file "repo" link))
  (Files/createSymbolicLink (.toPath (file "repo" link)) (.toPath (io/file target)) (no-attributes)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (with-repository #(context-write "src/a.clj"))
  :leave-this-here)
