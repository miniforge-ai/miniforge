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
(ns ai.miniforge.pr-lifecycle.fix-helper-match
  "Whether one git config value is a value the helper allowlist
   (`fix-helper-rules/rules`) allows. Values are compared whole, as
   strings; nothing in them is parsed. An entry's program word is found as
   git and the shell find it (`fix-helper-paths/program-path`), and an
   absolute one must be a regular file its owner may execute, outside the
   worktree and its git dirs."
  (:require
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} credential-program-prefix
  "What git puts before a credential helper's short name to name its
   program: `git credential-<name>` runs git-credential-<name>."
  "git-credential-")

(defn ^{:stratum 0} matches?
  "True when key `k` matches one of `regexes` whole, `.` matching any
   character, a line terminator included: git takes a subsection name
   holding a carriage return, U+0085, U+2028 or U+2029."
  [regexes k]
  (boolean (some #(re-matches (re-pattern (str "(?s)" %)) k) regexes)))

(defn ^{:stratum 0} credential-key?
  "True when key `k` is a credential helper key of `rules`, `.` matching
   any character, as in `matches?`."
  [rules k]
  (boolean (re-matches (re-pattern (str "(?s)" (:fix-helpers/credential-helper-key rules))) k)))

(defn ^{:stratum 0} entry-text
  "`prefix` and program word `word`, then each of `args` after one space."
  [prefix word args]
  (apply str prefix word (map #(str " " %) args)))

(defn ^{:stratum 0} path-status
  "Nil when `p` is an absolute path spelled only with letters, digits and
   `.`, `_`, `+`, `,`, `@`, `-` and `/`: the shell git runs a value through
   reads such a path as one word, as written, and it holds no % for git
   to replace. Else {:reason :program-path-not-literal :path p}: a program
   found at a path the check does not accept."
  [p]
  (when-not (re-matches #"/[A-Za-z0-9._+,@/-]*" p)
    {:reason :program-path-not-literal :path p}))

(defn ^{:stratum 0} absolute-ok?
  "True when `p` is an absolute path to a regular file with its owner
   execute bit that this process may execute, not `inside?` the worktree
   or a git dir of `ctx` (`fix-helper-paths/context`)."
  [ctx p]
  (let [f (io/file p)]
    (and (str/starts-with? p "/") (.isFile f) (helper-paths/owner-executable? f) (.canExecute f)
         (not (helper-paths/inside? ctx p)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} several-readings?
  "True when more than one of `registry`'s regexes matches key `k`, as in
   `matches?`: the key names a program in more than one way. Such a key is
   judged and refused whatever its value, even when an exemption or an
   allowlist entry matches it: neither is tied to one registry regex, so
   neither is taken to cover every reading of the key."
  [registry k]
  (< 1 (count (filter #(matches? [%] k) registry))))

(defn ^{:stratum 1} allowed
  "The values the entries of `rules` for key `k` allow, each as [text
   status]: status nil when its program resolves in `ctx`, else why not,
   as {:reason}: :program-unresolved; :program-path-not-literal, with its
   :path, for a program found at a path `path-status` does not accept; or
   :git-not-in-exec-path for a credential helper's short name whose `git`
   the shell would not find in git's exec path. An entry gives its bare
   name, the file that name is found as, and each of its :paths.
   Under a credential helper key an entry with no prefix gives
   instead of the bare name the name after git-credential-, which git runs
   as `git credential-<name>` through the shell; that git must be the one
   in the exec path, which runs git-credential-<name> from there."
  [ctx rules k]
  (for [{entry-keys :keys :keys [program prefix args paths]} (:fix-helpers/entries rules)
        :when (matches? entry-keys k)
        :let [found (helper-paths/program-path ctx program)
              short? (and (credential-key? rules k) (= "" prefix))
              unresolved (when-not found {:reason :program-unresolved})]
        [word status] (concat
                       (when-not short? [[program unresolved]])
                       (when found [[(:program/path found) (path-status (:program/path found))]])
                       (for [p paths] [p (if (absolute-ok? ctx p) (path-status p) {:reason :program-unresolved})])
                       (when (and short? (str/starts-with? program credential-program-prefix))
                         [[(subs program (count credential-program-prefix))
                           (or unresolved
                               (when-not (= (str (io/file (:exec-path ctx) "git"))
                                            (:program/path (helper-paths/program-path ctx "git")))
                                 {:reason :git-not-in-exec-path}))]]))]
    [(entry-text prefix word args) status]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} judged?
  "True when key `k` is in `registry`, the regexes of the keys that run a
   program, and either no exempt key of `rules` matches it or more than one
   registry regex does (`several-readings?`)."
  [rules registry k]
  (and (matches? registry k)
       (or (several-readings? registry k) (not (matches? (map :key (:fix-helpers/exempt rules)) k)))))

(defn ^{:stratum 2} verdict
  "Nil when value `v` of key `k` is allowed in `ctx` (`allowed`), also an
   empty credential helper, which resets the list; else why not, as
   {:reason}: :not-allowed when no entry allows that text, or the status
   of an entry that does but whose program does not resolve or is found
   at a path the check does not accept. A key set without a value (nil)
   matches no entry, so it is not allowed."
  [ctx rules k v]
  (when-not (and (= "" v) (credential-key? rules k))
    (let [hits (keep (fn [[text status]] (when (= text v) (or status :allowed)))
                     (allowed ctx rules k))]
      (when-not (some #{:allowed} hits)
        (or (first hits) {:reason :not-allowed})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (entry-text "!" "gh" ["auth" "git-credential"])
  :leave-this-here)
