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
(ns ai.miniforge.mcp-context-server.context-cache.git-dirs
  "Where a write to a worktree path lands, and where git keeps the
   worktree's metadata: the part of `protected`'s check that follows links
   and asks git. It follows pr-lifecycle's `git-dir`, written again here for
   the reason `protected` gives. Its git runs without git-env's
   `repository-env-vars`, as `git-dir`'s does; git-env has no dependencies,
   so the server loads it."
  (:require [ai.miniforge.git-env.interface :as git-env]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.nio.file Files Path)
           (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private max-links
  "How many links `landing` follows on one path: the kernel's own limit,
   which stops a loop of links."
  40)

(def ^{:stratum 0} ^:private git-deadline-ms
  "How long git has to answer `git-dir-args`. It takes milliseconds, but the
   config it reads can be a FIFO no process writes, and git waits on that
   with no end, as would each request after this one."
  10000)

(def ^{:stratum 0} ^:private git-dir-args
  "git command printing the git dir, the common dir and the hooks dir, one
   per line."
  ["git" "rev-parse" "--absolute-git-dir" "--git-common-dir" "--git-path" "hooks"])

(def ^{:stratum 0} ^:private git-dir-count
  "The lines a complete answer to `git-dir-args` has."
  3)

(defn- ^{:stratum 0} drop-repository-env!
  "Removes git-env's `repository-env-vars`, the variables that would make
   git answer for another repository, from `env`, a process builder's
   environment. Returns `env`."
  [^java.util.Map env]
  (run! #(.remove env %) git-env/repository-env-vars)
  env)

(defn- ^{:stratum 0} start-git
  "Starts the git `builder` describes and returns its process. It is a
   function of its own so that a test can keep the git each write starts."
  ^Process [^ProcessBuilder builder]
  (.start builder))

(defn- ^{:stratum 0} in-repository?
  "True when `root` or a directory above it has a `.git` entry, a link to
   nothing included."
  [^Path root]
  (let [entry? (fn [^Path dir]
                 (let [git (.resolve dir ".git")]
                   (or (Files/isSymbolicLink git) (.exists (io/file (str git))))))]
    (boolean (some entry? (take-while some? (iterate #(.getParent ^Path %) root))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} landing
  "The canonical path a write to `path` reaches, with each symbolic link on
   it followed whether or not its target exists. `getCanonicalFile` alone
   stops at a dangling link, so it does not show the file a write to the
   link's target would create."
  ^Path [path]
  (let [absolute (.toAbsolutePath (.toPath (io/file (str path))))]
    (loop [cur (.getRoot absolute), parts (map str absolute), hops 0]
      (cond
        (and (Files/isSymbolicLink cur) (< hops max-links))
        (let [target (Files/readSymbolicLink cur)]
          (recur (if (.isAbsolute target) (.getRoot target) (.getParent cur))
                 (concat (map str target) parts)
                 (inc hops)))
        (seq parts)
        (recur (case (first parts)
                 ("" ".") cur
                 ".."     (or (.getParent cur) cur)
                 (.resolve cur ^String (first parts)))
               (rest parts)
               hops)
        :else (.toPath (.getCanonicalFile (.toFile cur)))))))

(defn- ^{:stratum 1} git-lines
  "The lines `git-dir-args` prints in `root`, or nil when git fails, cannot
   start or is not done by `git-deadline-ms`, when it is killed."
  [root]
  (let [builder (doto (ProcessBuilder. ^java.util.List git-dir-args)
                  (.directory (io/file (str root))))]
    (drop-repository-env! (.environment builder))
    (when-let [^Process git (try (start-git builder) (catch java.io.IOException _ nil))]
      (try
        (when (and (.waitFor git git-deadline-ms TimeUnit/MILLISECONDS) (zero? (.exitValue git)))
          (str/split-lines (slurp (.getInputStream git))))
        (finally (.destroyForcibly git))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} git-dirs
  "Where the git dir, common dir and hooks dir of the repository at `root`
   lead (`landing`), as git prints them, since a `.git` file, a linked
   worktree and core.hooksPath each move one. [] outside a repository, nil
   when git cannot answer inside one."
  [^Path root]
  (let [lines (git-lines root)]
    (when (or (= git-dir-count (count lines)) (not (in-repository? root)))
      (mapv #(landing (.resolve root ^String %)) lines))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (git-dirs (landing "."))   ; => [<git dir> <common dir> <hooks dir>] in a repository
  (landing "./src/a.clj")    ; => the canonical path a write there reaches
  :leave-this-here)
