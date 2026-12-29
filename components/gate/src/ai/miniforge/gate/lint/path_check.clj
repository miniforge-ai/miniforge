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
  "A POSIX sh script printing, for each of its arguments, paths relative
   to the working directory, a letter and the path, ending in a NUL. I: a
   regular file with one link at that very path under the directory, not
   itself a symbolic link, resolved by `realpath` (links followed) to
   itself, and seen by `find` with a link count of 1. N: a regular file
   that `realpath` resolves to another name, as a name in another case
   does on a file system that ignores case, or a path through a linked
   directory. H: a regular file that resolves to itself and has more than
   one link. L: a link, a directory, a submodule or a vanished path. Once
   a path is a regular file, `realpath` and `find` have no reason to fail
   on it, so either failing ends the script nonzero, never with a list
   silently cut short. `./` keeps a name that starts with `-` from being
   read as an option; the `x` sentinel keeps the trailing line breaks of
   a resolved name and of the working directory's."
  (str "root=$(realpath . && printf x) || exit 1; root=${root%?x}; "
       "for p; do c=L; if [ -f \"./$p\" ] && [ ! -L \"./$p\" ]; then c=N; "
       "f=$(realpath \"./$p\" && printf x) || exit 2; f=${f%?x}; "
       "if [ \"$f\" = \"$root/$p\" ]; then c=H; m=$(find \"./$p\" -links 1) || exit 2; [ -z \"$m\" ] || c=I; fi; fi; "
       "printf '%s%s\\000' \"$c\" \"$p\"; done; exit 0"))

(def ^{:stratum 0} kinds
  "What each letter `in-place-script` prints says of its path."
  {"I" :in-place "N" :misnamed "H" :hard-linked "L" :left-out})

(def ^{:stratum 0} absent-script
  "A POSIX sh script printing each of its arguments, deleted paths
   relative to the working directory, at which nothing is left, not even a
   dangling link, and whose directories, up to the nearest one that
   exists, are no link, that one resolving to itself: a command given the
   path reaches no file through a link, even one that makes the
   directories on its way. The working directory always exists, so the
   walk ends. Each printed path ends in a NUL; failure and the `x`
   sentinel as `in-place-script`'s."
  (str "root=$(realpath . && printf x) || exit 1; root=${root%?x}; "
       "for p; do [ -e \"./$p\" ] || [ -L \"./$p\" ] && continue; d=./$p; ok=; "
       "while d=${d%/*}; [ ! -L \"$d\" ]; do [ -e \"$d\" ] || continue; "
       "r=$(realpath \"$d\" && printf x) || exit 2; r=${r%?x}; "
       "[ \"$r\" = \"$root${d#.}\" ] && ok=1; break; done; "
       "[ -z \"$ok\" ] || printf '%s\\000' \"$p\"; done; exit 0"))

(defn ^{:stratum 0} accounted
  "The paths of SORTED (`in-place`) that a command is given or that a gate
   refuses: all but those `in-place-script` marks L. None when SORTED is
   nil."
  [sorted]
  (into [] (mapcat #(get sorted %)) [:in-place :misnamed :hard-linked]))

(defn ^{:stratum 0} refused-entries
  "A gate error for each kind of path in SORTED (`in-place`) that no
   command may be given and REFUSALS maps to `[type message-key]`, naming
   the paths of that kind that an entry of ENTRIES (declared linters or
   formatters) covers. The gate cannot check them, so it denies with
   them whether or not the check is required."
  [refusals entries sorted]
  (into []
        (keep (fn [[kind [type message-key]]]
                (let [paths (get sorted kind)
                      files (filterv (complement (set (declaration/uncovered-paths entries paths))) paths)]
                  (when (seq files)
                    {:type type :files files :message (messages/t message-key {:files (str/join ", " files)})}))))
        refusals))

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

(defn- ^{:stratum 0} printed
  "The entries SCRIPT prints, each ended by a NUL, run where the checkout
   is over NAMED, or nil when it cannot run or exits nonzero."
  [ctx script named]
  (let [out (if (seq named) (git-change/run ctx (into ["sh" "-c" script "sh"] named)) "")]
    (when out
      (into [] (remove empty?) (str/split out #"\u0000")))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} in-place
  "The changed PATHS sorted by `in-place-script`: {:in-place :misnamed
   :hard-linked}, each a vector in the order of PATHS, those a command may
   rewrite in place first; or nil when the check cannot run. A path the
   script marks L is in none of them. A path holding `replacement-char`
   is not handed to the script, and it, like one the script did not print
   back as handed (an argument encoding other than UTF-8 can change it),
   is misnamed: the file it names may not be the one git listed."
  [ctx paths]
  (let [named   (into [] (remove #(str/includes? % replacement-char)) paths)
        entries (printed ctx in-place-script named)
        found   (select-keys (into {} (map (juxt #(subs % 1) #(subs % 0 1))) entries) named)]
    (when entries
      (dissoc (merge {:in-place [] :misnamed [] :hard-linked []}
                     (group-by #(get kinds (get found %) :misnamed) paths))
              :left-out))))

(defn ^{:stratum 1} absent
  "The deleted PATHS a command may be given (`absent-script`), or nil
   when the check cannot run. A path holding `replacement-char`, or one
   the script was handed changed (an argument encoding other than UTF-8
   can do that), is left out: the file it names may not be the one git
   listed."
  [ctx paths]
  (let [named (into [] (remove #(str/includes? % replacement-char)) paths)]
    (some->> (printed ctx absent-script named) (filterv (set named)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (in-place {:execution/worktree-path "."} ["deps.edn" "no-such-file.clj"])
  (absent {:execution/worktree-path "."} ["no-such-file.clj" "deps.edn"])
  (left-out-entry :lint-left-out :lint/left-out [{:extensions ["clj"]}] ["a.clj" "b.clj" "c.md"] ["a.clj"])
  :leave-this-here)
