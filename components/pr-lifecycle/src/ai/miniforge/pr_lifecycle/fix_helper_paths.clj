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
  "Which file a helper program's bare name runs, found as git finds it,
   and whether the worktree or a git dir can change that file. `context`
   reads PATH, git's exec path and the real paths of the worktree and its
   git dirs; `program-path` looks a name up there; `inside?` tells whether
   a path, through each hop of its link chain, leads into the worktree or
   a git dir. Only where a file is gets judged here: a PATH directory or a
   program outside the worktree and git dirs is safe whoever can write it,
   and whether its owner could change it is for the caller to judge. Reads
   the file system and runs no program."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute PosixFilePermission)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} real-path
  "The real path of file `f`, links resolved and, on a case-insensitive
   file system, in the case on disk; nil when it does not exist."
  [f]
  (try+
    (str (.toRealPath (.toPath (io/file f)) (make-array LinkOption 0)))
    (catch Exception _ nil)))

(defn ^{:stratum 0} under?
  "True when real path `p` is one of `roots` or below one, by whole path
   components: every absolute path is below the root `/`."
  [roots p]
  (boolean (and p (some #(or (= p %) (str/starts-with? p (cond-> % (not (str/ends-with? % "/")) (str "/"))))
                        roots))))

(defn ^{:stratum 0} followed-paths
  "Every path resolving absolute path `p` passes through: its root, each
   directory and entry on the way as written, and for each symbolic link,
   followed one hop at a time (`Files/readSymbolicLink`), the paths of its
   target, a relative one taken from where the link is and `..` from where
   the walk has got to.
   Nil when the walk follows more than `max-links` links or meets a link
   that cannot be read or leads to no file."
  [max-links p]
  (let [^Path path (.toPath (io/file p))]
    (loop [^Path at (.getRoot path) parts (map str path) links 0 seen [(.getRoot path)]]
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

(defn ^{:stratum 0} owner-executable?
  "True when file `f` has its owner execute bit, the test git's own PATH
   lookup makes; the shell's asks instead whether this process may
   execute it, which is the answer on a file system without POSIX
   permissions. False when `f` cannot be read."
  [f]
  (try+
    (contains? (Files/getPosixFilePermissions (.toPath (io/file f)) (make-array LinkOption 0))
               PosixFilePermission/OWNER_EXECUTE)
    (catch UnsupportedOperationException _ (.canExecute (io/file f)))
    (catch Exception _ false)))

(defn ^{:stratum 0} path-candidates
  "Every entry named `n` in directories `dirs`, in their order, that
   exists, a link included whether or not it leads to a file."
  [dirs n]
  (filter #(Files/exists (.toPath ^File %) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
          (map #(io/file % n) dirs)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inside?
  "True when path `p` is in the worktree or a git dir: when a path its
   resolution passes through, a link's hops included (`followed-paths`),
   resolves to one of the real paths :roots of `ctx` or below one. A link
   there to a file outside, a link outside whose chain passes through them
   and a file not there yet are inside, since they can be replaced or
   added there; so is a relative path, a path with `..`, and a path whose
   chain is longer than :max-links or leads to no file. A hard link is not
   seen: a file outside that also has a name in the worktree or a git dir
   is outside. Both names are one file, with one owner and one set of
   permissions, so whoever can write it through the name there can write
   it through the one outside; whether its owner could change it is the
   caller's to judge, as for any file outside."
  [{:keys [roots max-links]} p]
  (let [seen (when (and (str/starts-with? p "/") (not-any? #{".."} (str/split p #"/")))
               (followed-paths max-links p))]
    (or (nil? seen) (boolean (some #(under? roots (real-path (str %))) seen)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} context
  "What `program-path` reads for the worktree at `worktree-path`: the real
   paths of it and of its git dirs `git-dirs` (:roots), the PATH entries of
   `git-env` (:path), git's exec path `exec-path` (`git --exec-path`), the
   link limit `max-links`, and :unsafe-path? and :unsafe-exec-path?, true
   when a PATH entry or the exec path is nil, empty, relative or `inside?`,
   whether or not it exists, also true when the exec path holds a `:`, and
   both true when the worktree or a git dir is not an absolute path that
   exists, since then where they are is not known. git looks names up on
   its exec path first, then on PATH: it puts the exec path before PATH as
   one entry, so a `:` in it starts another entry, and it takes an empty
   or relative entry from the directory it runs in."
  [worktree-path git-dirs git-env exec-path max-links]
  (let [dirs (cons worktree-path git-dirs)
        ctx {:roots (vec (keep #(when (str/starts-with? (str %) "/") (real-path %)) dirs))
             :path (str/split (str (get git-env "PATH")) #":" -1)
             :exec-path exec-path
             :max-links max-links}
        unsafe? #(or (nil? %) (< (count (:roots ctx)) (count dirs)) (inside? ctx %))]
    (assoc ctx
           :unsafe-path? (boolean (some unsafe? (:path ctx)))
           :unsafe-exec-path? (or (unsafe? exec-path) (str/includes? exec-path ":")))))

(defn ^{:stratum 2} program-path
  "The file bare name `n` runs, as git looks it up in `ctx` (`context`):
   on the exec path, then PATH, the first regular file with its owner
   execute bit (`owner-executable?`), when it is also the first this
   process may execute, the file the shell runs. Returns :program/path,
   the file as found there, and :program/real-path, its real path. Nil
   when `n` holds a `/`, when PATH or the exec path is unsafe, when no
   file is found or the two lookups pick different files, and when any
   entry named `n` on the exec path or PATH, a link or a file either
   lookup skips included (`path-candidates`), is `inside?`: the worktree
   or a git dir could make it the file that runs, and a shell that cannot
   execute the file found, as when the interpreter its first line names
   is missing, can go on to a later entry."
  [{:keys [path exec-path unsafe-path? unsafe-exec-path?] :as ctx} n]
  (when-not (or unsafe-path? unsafe-exec-path? (str/includes? n "/"))
    (let [entries (path-candidates (cons exec-path path) n)
          files (filter #(.isFile ^File %) entries)
          run (first (filter #(.canExecute ^File %) files))]
      (when (and run
                 (= run (first (filter owner-executable? files)))
                 (not-any? #(inside? ctx (str %)) entries))
        {:program/path (str run) :program/real-path (real-path run)}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (program-path (context (real-path ".") [(real-path ".git")] {"PATH" (System/getenv "PATH")}
                  "/usr/libexec/git-core" 40)
                "git")
  :leave-this-here)
