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
  "Where the files a helper command names are, as git finds them, for
   `fix-helpers`: real paths, the paths resolving a path passes through
   (`followed-paths`), whether a path is in the worktree or a git dir
   (`inside?`), the file a program word runs (`program-path`), and the
   values an option word can carry (`option-values`). Reads the file system
   and runs no program."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute PosixFilePermission)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} expand-home
  "`word` with a leading `~` expanded to `home`; nil for `~user`, which
   is not resolved."
  [home word]
  (cond
    (= "~" word)                    home
    (str/starts-with? word "~/")    (str home (subs word 1))
    (str/starts-with? word "~")     nil
    :else                           word))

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

(defn ^{:stratum 0} cluster-letters
  "The letters of one-dash option word `word`: its first character after
   the dash, then each letter or digit up to the first that is not one,
   so `vF` for `-vF/x`; nil for any other word."
  [word]
  (second (re-find #"^-([^-][A-Za-z0-9]*)" (str word))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} option-values
  "What `word` leaves as a value joined to an option: the rest after
   `--option=`, or, for a one-dash word, the rest after each of its
   letters (`cluster-letters`), since any of them can be the one that
   takes the rest as its value, as `F` does in `-vF<path>`."
  [word]
  (if-let [v (second (re-matches #"--[^=]+=(.+)" word))]
    [v]
    (keep #(not-empty (subs word (+ 2 %))) (range (count (cluster-letters word))))))

(defn ^{:stratum 1} inside?
  "True when path `p`, `~` expanded and taken from the worktree when
   relative, is in the worktree or a git dir of `ctx`
   (`fix-helpers/context`): when a path its resolution passes through, a
   link's hops included (`followed-paths`), resolves to one of :roots or
   below one. A link there to a file outside, a link outside whose chain
   passes through them and a file not there yet are inside, since git can
   replace or add them after the check; so is every relative path, every
   path with a `..`, a path whose chain is longer than :max-links or leads
   to no file, and `~user`, which is not resolved."
  [{:keys [worktree home roots max-links]} p]
  (let [w (expand-home home p)
        seen (when (and w (not-any? #{".."} (str/split w #"/")))
               (followed-paths max-links (if (str/starts-with? w "/") w (str (io/file worktree w)))))]
    (or (nil? seen) (boolean (some #(under? roots (real-path (str %))) seen)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} program-path
  "The real path of the program `word` names, the first word of a helper
   command, as git finds it: for a credential helper that is neither a `!`
   command nor an absolute path (`credential?`), only
   `git-credential-<word>`, never `<word>` itself; otherwise `~` expanded,
   an absolute path as it is, a path with a `/` from the worktree, which is
   the directory git runs helpers in, and a bare name. A name is looked up
   on git's exec path, then PATH, as the first regular file this process may
   execute, which the shell runs, when it is also the first with its owner
   execute bit, which git's own lookup runs (`owner-executable?`): a file
   either skips does not hide the one that runs. Nil when it resolves to no
   file, when the two lookups pick different files, when the file a name
   finds is `inside?` the worktree or a git dir, through a link's chain
   included, and for a name when PATH or the exec path is unsafe
   (`fix-helpers/context`), since a session could put the program there."
  [{:keys [worktree home path exec-path unsafe-path? unsafe-exec-path?] :as ctx} credential? word]
  (let [on-path (fn [n]
                  (when-not (or unsafe-path? unsafe-exec-path?)
                    (let [files (filter #(.isFile ^File %)
                                        (map #(io/file % n) (remove nil? (cons exec-path path))))
                          run (first (filter #(.canExecute ^File %) files))]
                      (when (and (= run (first (filter owner-executable? files)))
                                 (not (and run (inside? ctx (str run)))))
                        (some-> run real-path)))))]
    (if (and credential? (not (str/starts-with? word "/")))
      (on-path (str "git-credential-" word))
      (when-let [w (expand-home home word)]
        (cond
          (str/starts-with? w "/") (real-path w)
          (str/includes? w "/")    (real-path (io/file worktree w))
          :else                    (on-path w))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (inside? {:worktree "." :home (System/getProperty "user.home") :roots [(real-path ".")]} "scripts/x")
  :leave-this-here)
