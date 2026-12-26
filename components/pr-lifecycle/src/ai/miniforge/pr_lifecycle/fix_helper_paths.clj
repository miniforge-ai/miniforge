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
(ns ai.miniforge.pr-lifecycle.fix-helper-paths
  "Whether a path, through each hop of its link chain, leads into the
   worktree or a git dir (`inside?`). Reads the file system and runs no
   program."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file Files LinkOption Path)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} real-path
  "The real path of file `f`, links resolved and, on a case-insensitive
   file system, in the case on disk; nil when it does not exist."
  [f]
  (try+
   (str (.toRealPath (.toPath (io/file f)) (make-array LinkOption 0)))
   (catch Exception _ nil)))

(defn ^{:stratum 0} under?
  "True when real path `p` is one of `roots` or below one."
  [roots p]
  (boolean (and p (some #(or (= p %) (str/starts-with? p (str % "/"))) roots))))

(defn ^{:stratum 0} followed-paths
  "Every path resolving absolute path `p` passes through: each directory and
   entry on the way as written, and for each symbolic link, followed one hop
   at a time (`Files/readSymbolicLink`), the paths of its target, a relative
   one taken from where the link is and `..` from where the walk has got to.
   Nil when the walk follows more than `max-links` links or meets a link
   that cannot be read or leads to no file."
  [max-links p]
  (let [^Path path (.toPath (io/file p))]
    (loop [^Path at (.getRoot path) parts (map str path) links 0 seen []]
      (if-let [[part & more] (seq parts)]
        (case part
          "." (recur at more links seen)
          ".." (let [up (or (.getParent at) at)] (recur up more links (conj seen up)))
          (let [entry (.resolve at ^String part)]
            (if (Files/isSymbolicLink entry)
              (when-let [^Path target (when (< links max-links)
                                        (try+ (when (Files/exists entry (make-array LinkOption 0))
                                                (Files/readSymbolicLink entry))
                                              (catch Exception _ nil)))]
                (recur (if (.isAbsolute target) (.getRoot target) at) (concat (map str target) more)
                       (inc links) (conj seen entry)))
              (recur entry more links (conj seen entry)))))
        seen))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inside?
  "True when path `p` is in the worktree or a git dir: when a path its
   resolution passes through, a link's hops included (`followed-paths`),
   resolves to one of the real paths :roots of `ctx` or below one. A link
   there to a file outside, a link outside whose chain passes through them
   and a file not there yet are inside, since they can be replaced or
   added there; so is a relative path, a path with `..`, and a path whose
   chain is longer than :max-links or leads to no file."
  [{:keys [roots max-links]} p]
  (let [seen (when (and (str/starts-with? p "/") (not-any? #{".."} (str/split p #"/")))
               (followed-paths max-links p))]
    (or (nil? seen) (boolean (some #(under? roots (real-path (str %))) seen)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (inside? {:roots [(real-path ".")] :max-links 40} (real-path "deps.edn"))
  :leave-this-here)
