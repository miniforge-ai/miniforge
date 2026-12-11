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
(ns ai.miniforge.pr-lifecycle.fix-helpers
  "Which entries of a git configuration the fix loop may not run with. A
   program key (`program-key?`) names a command git runs; its value is
   refused when the shell would read more into it than words
   (`shell-syntax?`), when its program does not resolve to a file
   outside the worktree and its git dirs (`program-path`), when the
   program is an interpreter that could load worktree code
   (`interpreter-refused?`), or when another word names an existing file
   inside them (`inside-word?`). A remote or insteadOf base on the ext::
   transport is refused too (`ext-transport?`), and so is an alias git
   would run for a credential helper, and every configuration while PATH
   has an entry a session can write (`context`'s :unsafe-path?). Paths are compared as real paths, so neither a
   link nor a change of case hides one. Reads the file system and runs
   no program: a helper binary outside the worktree that reads the
   worktree itself is not seen."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute PosixFilePermission)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} helper-rules
  "The interpreters and code options of
   config/pr-lifecycle/fix-helpers.edn, read once."
  (delay (edn/read-string (slurp (io/resource "config/pr-lifecycle/fix-helpers.edn")))))

(defn ^{:stratum 0} program-key?
  "True when config key `k`, as `git config --list` gives it (section
   and name lower-cased), names a program git runs: a filter driver; the
   ssh, askpass, fsmonitor and git proxy commands; an editor or pager; an
   interactive diff filter; a gpg program or ssh signing key command; a
   credential helper; an external diff, diff textconv or diff command; a
   merge driver; a remote's receive-pack or upload-pack, and upload-pack's
   pack-objects hook, which a push or fetch over a local path runs here;
   an alias, which git runs for a credential helper it finds no program
   for."
  [k]
  (boolean (re-matches (re-pattern (str/join "|" ["filter\\..+\\.(clean|smudge|process)"
                                                  "core\\.(sshcommand|askpass|fsmonitor|gitproxy|editor|pager)"
                                                  "sequence\\.editor" "pager\\..+" "interactive\\.difffilter"
                                                  "gpg\\.(.+\\.)?program" "gpg\\.ssh\\.defaultkeycommand"
                                                  "credential\\.(.+\\.)?helper"
                                                  "diff\\.external" "diff\\..+\\.(textconv|command)"
                                                  "merge\\..+\\.driver"
                                                  "remote\\..+\\.(receivepack|uploadpack)"
                                                  "uploadpack\\.packobjectshook" "alias\\..+"]))
                       (str k))))

(defn ^{:stratum 0} ext-transport?
  "True when config key `k` with `value` reaches the ext:: transport,
   which runs a shell command: a remote's URL or push URL on it, or an
   insteadOf rule whose base is one."
  [k value]
  (boolean (or (and (re-matches #"remote\..+\.(url|pushurl)" (str k))
                    (re-find #"(?i)^\s*ext::" (str value)))
               (re-matches #"(?i)url\.ext::.*\.(insteadof|pushinsteadof)" (str k)))))

(defn ^{:stratum 0} switch-value?
  "True when `value` of `k` is a git boolean where git reads one instead
   of a command: core.fsmonitor and pager.<cmd> take true or false."
  [k value]
  (boolean (and (re-matches #"core\.fsmonitor|pager\..+" (str k))
                (re-matches #"(?i)true|false|yes|no|on|off|1|0" (str/trim (str value))))))

(defn ^{:stratum 0} credential-lookup?
  "True when git looks the program of `value`, a value of config key `k`,
   up as `git-credential-<name>`: a credential helper that is not a `!`
   command."
  [k value]
  (and (str/starts-with? (str k) "credential.")
       (not (str/starts-with? (str/trim (str value)) "!"))))

(defn ^{:stratum 0} shell-syntax?
  "True when helper command `value`, after git's leading `!`, holds a
   character the shell expands or interprets beyond splitting words:
   variables, command substitution, separators, pipes, redirection,
   subshells, quotes, escapes, globs and braces."
  [value]
  (boolean (re-find #"[$`;|&()<>\n\r\\\"'*?\[\]{}]" (str/replace-first (str value) #"^\s*!" ""))))

(defn ^{:stratum 0} words
  "The words of helper command `value`: git's leading `!` removed, split
   on whitespace."
  [value]
  (remove str/blank? (str/split (str/replace-first (str/trim (str value)) #"^!" "") #"\s+")))

(defn ^{:stratum 0} expand-home
  "`word` with a leading `~` expanded to `home`; nil for `~user`, which
   is not resolved."
  [home word]
  (cond
    (= "~" word)                    home
    (str/starts-with? word "~/")    (str home (subs word 1))
    (str/starts-with? word "~")     nil
    :else                           word))

(defn ^{:stratum 0} option-value
  "`word` without a leading `--option=` or one-letter `-x` prefix: what
   a path joined to an option leaves."
  [word]
  (or (second (re-matches #"--[^=]+=(.+)" word))
      (second (re-matches #"-[^-](.+)" word))
      word))

(defn ^{:stratum 0} interpreter?
  "True when `program`, a helper's first word, or `resolved`, its real
   path, has a base name one of the regexes `patterns` matches."
  [patterns program resolved]
  (boolean (some (fn [n] (some #(re-matches % n) patterns))
                 (keep #(some-> % str (str/split #"/") last) [program resolved]))))

(defn ^{:stratum 0} code-option?
  "True when `arg` is an option that gives an interpreter code or a
   module to load: one dash with a letter of `short` among its letters,
   or two dashes and a name in `long`, with or without `=value`."
  [{:keys [short long]} arg]
  (boolean (or (and (re-matches #"-[^-].*" arg) (some #(str/includes? (subs arg 1) (str %)) short))
               (some #(re-matches (re-pattern (str "--\\Q" % "\\E(=.*)?")) arg) long))))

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
