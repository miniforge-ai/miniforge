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
   outside the worktree and its git dirs (`program-path`), or when
   another word names an existing file inside them (`inside-word?`). A
   remote or insteadOf base on the ext:: transport is refused too
   (`ext-transport?`), and so is every configuration while PATH has an
   entry a session can write (`context`'s :unsafe-path?). Paths are compared as real paths, so neither a
   link nor a change of case hides one. Reads the file system and runs
   no program: a helper binary outside the worktree that reads the
   worktree itself is not seen."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file LinkOption)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} program-key?
  "True when config key `k`, as `git config --list` gives it (section
   and name lower-cased), names a program git runs: a filter driver; the
   ssh, askpass, fsmonitor and git proxy commands; an editor or pager; an
   interactive diff filter; a gpg program or ssh signing key command; a
   credential helper; an external diff, diff textconv or diff command; a
   merge driver; a remote's receive-pack or upload-pack, and upload-pack's
   pack-objects hook, which a push or fetch over a local path runs here."
  [k]
  (boolean (re-matches (re-pattern (str/join "|" ["filter\\..+\\.(clean|smudge|process)"
                                                  "core\\.(sshcommand|askpass|fsmonitor|gitproxy|editor|pager)"
                                                  "sequence\\.editor" "pager\\..+" "interactive\\.difffilter"
                                                  "gpg\\.(.+\\.)?program" "gpg\\.ssh\\.defaultkeycommand"
                                                  "credential\\.(.+\\.)?helper"
                                                  "diff\\.external" "diff\\..+\\.(textconv|command)"
                                                  "merge\\..+\\.driver"
                                                  "remote\\..+\\.(receivepack|uploadpack)"
                                                  "uploadpack\\.packobjectshook"]))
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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} context
  "What the checks read for the worktree at `worktree-path`: its real
   path (its absolute path when it does not exist), the real paths of it
   and its git dirs `git-dirs` (`roots`), the home directory and the PATH
   entries of `git-env`, git's exec path `exec-path` (nil when unknown),
   and :unsafe-path?, true when a PATH entry is empty or relative, which
   git and its helpers resolve in the worktree they run in, or lies in
   the worktree or a git dir: a program found there, git's default ssh
   and gpg included, is one a session can write."
  [worktree-path git-dirs git-env exec-path]
  (let [roots (vec (keep real-path (remove nil? (cons worktree-path git-dirs))))
        path  (str/split (str (get git-env "PATH")) #":" -1)]
    {:worktree     (or (real-path worktree-path) (.getAbsolutePath (io/file (str worktree-path))))
     :roots        roots
     :home         (or (get git-env "HOME") (System/getProperty "user.home"))
     :path         path
     :exec-path    exec-path
     :unsafe-path? (boolean (some #(or (not (str/starts-with? % "/")) (under? roots (real-path %))) path))}))

(defn ^{:stratum 1} program-entries
  "The entries of config `entries` whose key is a `program-key?`, by key."
  [entries]
  (into (sorted-map) (filter (comp program-key? key)) entries))

(defn ^{:stratum 1} program-path
  "The real path of the program `word` names, the first word of a helper
   command, as git finds it: `~` expanded, an absolute path as it is, a
   path with a `/` from the worktree, which is the directory git runs
   helpers in, and a bare name from git's exec path, then PATH; for a
   credential helper without `!` (`credential?`), `git-credential-<name>`
   first. Nil when it resolves to no file, and for a bare name when PATH
   is unsafe (`context`), since a session could put the program there."
  [{:keys [worktree home path exec-path unsafe-path?]} credential? word]
  (when-let [w (expand-home home word)]
    (cond
      (str/starts-with? w "/") (real-path w)
      (str/includes? w "/")    (real-path (io/file worktree w))
      unsafe-path?             nil
      :else (some (fn [f] (when (.isFile ^java.io.File f) (real-path f)))
                  (for [n (if credential? [(str "git-credential-" w) w] [w])
                        d (remove nil? (cons exec-path path))]
                    (io/file d n))))))

(defn ^{:stratum 1} inside-word?
  "True when `word`, an argument of a helper command, names an existing
   file in the worktree or a git dir: as written, without an option
   prefix (`option-value`), or after an `=`, with `~` expanded and a
   relative path taken from the worktree. A `~user` word counts as
   inside, since it is not resolved."
  [{:keys [worktree roots home]} word]
  (let [stripped (option-value word)]
    (boolean
     (some (fn [candidate]
             (let [w (expand-home home candidate)]
               (or (nil? w)
                   (under? roots (real-path (if (str/starts-with? w "/") w (io/file worktree w)))))))
           (distinct (remove str/blank? [word stripped (second (str/split stripped #"=" 2))]))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} refused?
  "True when the fix loop may not run with config key `k` set to
   `value`, read in context `ctx` (`context`): an ext:: transport, or a
   program key whose value is shell syntax, names a program that does not
   resolve outside the worktree and its git dirs, or has a word naming a
   file inside them. A blank value runs nothing; a git boolean where git
   takes one is not a command."
  [ctx k value]
  (let [[program & args] (words value)]
    (cond
      (ext-transport? k value)                  true
      (not (program-key? k))                    false
      (or (nil? program) (switch-value? k value)) false
      (shell-syntax? value)                     true
      :else
      (let [credential? (and (str/starts-with? (str k) "credential.")
                             (not (str/starts-with? (str/trim (str value)) "!")))
            resolved (program-path ctx credential? program)]
        (or (nil? resolved)
            (under? (:roots ctx) resolved)
            (boolean (some (partial inside-word? ctx) args)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refused? (context "." [".git"] (into {} (System/getenv)) nil) "filter.lfs.process" "git-lfs filter-process")
  :leave-this-here)
