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
(ns ai.miniforge.gate.lint.path-check
  "Which of a change's paths the :format and :lint gates may give a
   declared command, which can rewrite what it is given. Each check runs
   where the checkout is (host or capsule), so the command writes only
   files the change touched, at the paths git listed."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} replacement-char
  "What decoding puts where a path's bytes are not UTF-8. A path holding
   it may name another file than the one git listed."
  "\uFFFD")

(def ^{:stratum 0} in-place-script
  "A POSIX sh script printing each of its arguments, paths relative to the
   working directory, that names a regular file with one link at that very
   path under the directory: not itself a symbolic link, resolved by
   `realpath` (links followed) to itself, and seen by `find` with a link
   count of 1. A link, a path through a linked directory, a hard-linked
   file, a directory, a submodule or a vanished path is left out. Each
   printed path ends in a NUL. Once a path is a regular file, `realpath`
   and `find` have no reason to fail on it, so either failing ends the
   script nonzero, never with a list silently cut short. `./` keeps a name
   that starts with `-` from being read as an option; the `x` sentinel
   keeps a resolved name's trailing line breaks."
  (str "root=$(realpath .) || exit 1; "
       "for p; do [ -f \"./$p\" ] && [ ! -L \"./$p\" ] || continue; "
       "f=$(realpath \"./$p\" && printf x) || exit 2; f=${f%?x}; [ \"$f\" = \"$root/$p\" ] || continue; "
       "m=$(find \"./$p\" -links 1) || exit 2; [ -z \"$m\" ] || printf '%s\\000' \"$p\"; done; exit 0"))

(def ^{:stratum 0} absent-script
  "A POSIX sh script printing each of its arguments, deleted paths
   relative to the working directory, at which nothing is left, not even a
   dangling link, and whose directories, up to the nearest one that
   exists, are no link, that one resolving to itself: a command given the
   path reaches no file through a link, even one that makes the
   directories on its way. The working directory always exists, so the
   walk ends. Output and failure as `in-place-script`'s."
  (str "root=$(realpath .) || exit 1; "
       "for p; do [ -e \"./$p\" ] || [ -L \"./$p\" ] && continue; d=./$p; ok=; "
       "while d=${d%/*}; [ ! -L \"$d\" ]; do [ -e \"$d\" ] || continue; "
       "r=$(realpath \"$d\" && printf x) || exit 2; r=${r%?x}; "
       "[ \"$r\" = \"$root${d#.}\" ] && ok=1; break; done; "
       "[ -z \"$ok\" ] || printf '%s\\000' \"$p\"; done; exit 0"))

(defn ^{:stratum 0} left-out-entry
  "The gate entry of TYPE naming the PATHS that an entry of ENTRIES
   (declared linters or formatters) covers but that are not in GIVEN,
   with the message MESSAGE-KEY; nil when there are none."
  [type message-key entries paths given]
  (let [skipped  (into (set given) (declaration/uncovered-paths entries paths))
        left-out (filterv (complement skipped) paths)]
    (when (seq left-out)
      {:type    type
       :files   left-out
       :message (messages/t message-key {:path  declaration/config-path
                                         :files (str/join ", " left-out)})})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked
  "The PATHS SCRIPT prints back, run where the checkout is, or nil when
   it cannot run or exits nonzero. A path holding `replacement-char`, or
   one the script was handed changed (an argument encoding other than
   UTF-8 can do that), is left out: the file it names may not be the one
   git listed."
  [ctx script paths]
  (let [named (into [] (remove #(str/includes? % replacement-char)) paths)
        out   (if (seq named) (git-change/run ctx (into ["sh" "-c" script "sh"] named)) "")]
    (when out
      (into [] (comp (remove empty?) (filter (set named))) (str/split out #"\u0000")))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} in-place
  "The changed PATHS a command may rewrite in place (`in-place-script`),
   or nil when the check cannot run."
  [ctx paths]
  (checked ctx in-place-script paths))

(defn ^{:stratum 2} absent
  "The deleted PATHS a command may be given (`absent-script`), or nil
   when the check cannot run."
  [ctx paths]
  (checked ctx absent-script paths))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (in-place {:execution/worktree-path "."} ["deps.edn" "no-such-file.clj"])
  (absent {:execution/worktree-path "."} ["no-such-file.clj" "deps.edn"])
  (left-out-entry :lint-left-out :lint/left-out [{:extensions ["clj"]}] ["a.clj" "b.clj" "c.md"] ["a.clj"])
  :leave-this-here)
