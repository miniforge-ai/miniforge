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
   program key (`program-key?`, the keys the host git guard watches too)
   names a command git runs or config it loads; its value is refused when
   the shell would read more into it than words (`shell-syntax?`), when its
   program does not resolve to a file outside the worktree and its git dirs
   (`helper-paths/program-path`), when the program is an interpreter that
   could load worktree code (`interpreter-refused?`), git given a config
   option (`option-refused?`), ssh given a config file or a setting off its
   list (`ssh-refused?`), when a word is a project runner, which reads its
   project from the directory it runs in, or when another word names a path
   inside them (`inside-word?`). A non-shell alias is refused when it gives
   git a config option or names a path inside them, and a leading `!` for a
   key that is not an alias or credential helper (`bang-key?`). A remote or
   insteadOf base on the ext:: transport is refused too (`ext-transport?`),
   and so are a remote's vcs, which names a remote helper git runs, an alias
   git would run for a credential helper, and every configuration while PATH
   or the exec path has an entry a session can write (`context`'s
   :unsafe-path? and :unsafe-exec-path?). A path is inside when a path its
   resolution passes through, a link's hops included, resolves into them, or
   it has a `..` (`helper-paths/inside?`), so neither a link, a change of
   case nor a file added later hides one. Reads the file system and runs no
   program: it judges where a program is and what its words name, not what
   the program does once it runs."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.nio.file Files LinkOption)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} program-key?
  "True when config key `k`, as `git config --list` gives it (section
   and name lower-cased), makes git run a program or load config that
   can: it matches whole one of `dag/command-config-keys`, the keys the
   host git guard watches, such as a filter driver, the ssh command, an
   editor, a credential helper, a hook, `include.path` or an alias, which
   git runs for a credential helper it finds no program for. A subsection
   may hold any character, a line separator included."
  [k]
  (boolean (re-matches (re-pattern (str "(?s)(?:" (str/join "|" dag/command-config-keys) ")")) (str k))))

(defn ^{:stratum 0} ext-transport?
  "True when config key `k` with `value` reaches the ext:: transport,
   which runs a shell command: a remote's URL or push URL on it, or an
   insteadOf rule whose base is one."
  [k value]
  (boolean (or (and (re-matches #"(?s)remote\..+\.(url|pushurl)" (str k))
                    (re-find #"(?i)^\s*ext::" (str value)))
               (re-matches #"(?is)url\.ext::.*\.(insteadof|pushinsteadof)" (str k)))))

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

(defn ^{:stratum 0} bang-key?
  "True when git reads a leading `!` in the value of config key `k` as
   the mark of a shell command: an alias or a credential helper. For any
   other key the `!` is part of the command."
  [k]
  (boolean (re-matches #"(?s)alias\..*|credential\.(.*\.)?helper" (str k))))

(defn ^{:stratum 0} alias-words
  "The arguments git splits non-shell alias `value` into, as its
   split_cmdline does: whitespace outside quotes separates them; single
   quotes keep what they hold; double quotes keep it but for a
   backslash, which keeps the next character, as it does outside quotes.
   Nil for an unclosed quote or a trailing backslash, which git refuses."
  [value]
  (loop [[c & more :as cs] (seq (str value)) q nil word nil out []]
    (cond
      (empty? cs) (when-not q (cond-> out word (conj word)))
      (and (nil? q) (Character/isWhitespace (char c))) (recur more nil nil (cond-> out word (conj word)))
      (and (nil? q) (#{\' \"} c)) (recur more c (str word) out)
      (= c q) (recur more nil (str word) out)
      (and (= c \\) (not= q \')) (when (seq more) (recur (rest more) q (str word (first more)) out))
      :else (recur more q (str word c) out))))

(defn ^{:stratum 0} path-word?
  "True when `word` names a path, not a bare name: it starts with `~` or
   holds a `/`."
  [word]
  (boolean (re-find #"^~|/" (str word))))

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

(defn ^{:stratum 0} option-of?
  "True when `arg` is one of `options`, alone or joined to a value by `=`."
  [options arg]
  (boolean (some #(or (= % arg) (str/starts-with? arg (str % "="))) options)))

(defn ^{:stratum 0} context
  "What the checks read for the worktree at `worktree-path`: its real
   path (its absolute path when it does not exist), the real paths of it
   and its git dirs `git-dirs` (`roots`), the home directory and the PATH
   entries of `git-env`, git's exec path `exec-path` (nil when unknown),
   the interpreters, code options, stdin roots, project runners, git and
   ssh rules and the link limit of `rules/helper-rules`, and :unsafe-path?
   and :unsafe-exec-path?,
   true when a PATH entry or the exec path is empty or relative, which git
   and its helpers resolve in the worktree they run in, or is inside the
   worktree or a git dir (`helper-paths/inside?`), whether or not it
   exists: a program found there is one a session can write."
  [worktree-path git-dirs git-env exec-path]
  (let [roots (vec (keep helper-paths/real-path (remove nil? (cons worktree-path git-dirs))))
        path  (str/split (str (get git-env "PATH")) #":" -1)
        home  (or (get git-env "HOME") (System/getProperty "user.home"))
        worktree (or (helper-paths/real-path worktree-path) (.getAbsolutePath (io/file (str worktree-path))))
        max-links (:fix-helpers/max-links @rules/helper-rules)
        unsafe? #(or (not (str/starts-with? % "/"))
                     (helper-paths/inside? {:worktree worktree :home home :roots roots :max-links max-links} %))]
    {:interpreters (mapv re-pattern (:fix-helpers/interpreters @rules/helper-rules))
     :code-options (:fix-helpers/code-options @rules/helper-rules)
     :stdin-roots  (:fix-helpers/stdin-roots @rules/helper-rules)
     :project-runners (mapv re-pattern (:fix-helpers/project-runners @rules/helper-rules))
     :git-programs (mapv re-pattern (:fix-helpers/git-programs @rules/helper-rules))
     :git-options  (:fix-helpers/git-options @rules/helper-rules)
     :ssh-programs (mapv re-pattern (:fix-helpers/ssh-programs @rules/helper-rules))
     :ssh-refused-options (set (:fix-helpers/ssh-refused-options @rules/helper-rules))
     :ssh-argument-options (set (:fix-helpers/ssh-argument-options @rules/helper-rules))
     :ssh-config-keys (into {} (map (fn [[k v]] [(str/lower-case k) v])) (:fix-helpers/ssh-config-keys @rules/helper-rules))
     :worktree     worktree
     :roots        roots
     :home         home
     :path         path
     :exec-path    exec-path
     :max-links    max-links
     :unsafe-path? (boolean (some unsafe? path))
     :unsafe-exec-path? (boolean (and exec-path (unsafe? exec-path)))}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} program-entries
  "The entries of config `entries` whose key is a `program-key?`, by key."
  [entries]
  (into (sorted-map) (filter (comp program-key? key)) entries))

(defn ^{:stratum 1} interpreter-refused?
  "True when a word of a helper command, `words`, is an interpreter or
   launcher of `ctx` (`context`), by its name or by its resolved path in
   `paths` (in the same order, nil where a word resolves to nothing),
   and the words after any such word could load worktree code: one
   is a code option (`code-option?`) or `-`, the stdin script operand;
   none names a script, so it reads code from stdin (a filter's stdin is
   the file); or one that is not an option is not an absolute path to a
   file outside the worktree and its git dirs, as written and as resolved
   (`helper-paths/inside?`), such as %f, which git fills in with a
   worktree file, or is one under the stdin roots, such as /dev/stdin. Git
   runs helpers in the worktree, so `node x` can load x.js and `python -m
   mod` a module from there without naming an existing path. Every word
   is searched, not only the first, so a launcher, listed or not, such as
   `stdbuf -o0 python3 -m mod` or `env /bin/sh`, is checked with the
   interpreter it runs."
  [{:keys [interpreters code-options stdin-roots home] :as ctx} words paths]
  (let [loads? (fn [args]
                 (let [plain (remove #(str/starts-with? % "-") args)]
                   (or (some (partial code-option? code-options) args)
                       (some #{"-"} args)
                       (empty? plain)
                       (some (fn [arg]
                               (let [w (helper-paths/expand-home home arg)
                                     p (when (and w (str/starts-with? w "/")) (helper-paths/real-path w))]
                                 (or (nil? p) (helper-paths/inside? ctx w)
                                     (helper-paths/under? stdin-roots w) (helper-paths/under? stdin-roots p))))
                             plain))))]
    (boolean (some (fn [[i w p]] (and (interpreter? interpreters w p) (loads? (drop (inc i) words))))
                   (map vector (range) words paths)))))

(defn ^{:stratum 1} inside-word?
  "True when `word`, an argument of a helper command, names a path in the
   worktree or a git dir. Its candidates are the word as written and each
   value an option could take from it (`helper-paths/option-values`), each
   also after an `=` and without a leading `!`. One that is absolute or
   starts with `~`, or is a relative path (`path-word?`) that is neither an
   option nor holds an `=`, is inside as `helper-paths/inside?` decides,
   whether or not it exists, so a relative one always is. Any other is
   inside when the worktree has an entry of that name, a link included."
  [{:keys [worktree] :as ctx} word]
  (let [path? #(and (path-word? %) (or (re-find #"^[/~]" %) (not (re-find #"^-|=" %))))]
    (boolean
     (some (fn [c]
             (if (path? c)
               (helper-paths/inside? ctx c)
               (Files/exists (.toPath (io/file worktree c)) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))
           (distinct (mapcat (juxt identity #(str/replace-first % #"^!" ""))
                             (remove str/blank? (mapcat (juxt identity #(second (str/split % #"=" 2)))
                                                        (cons word (helper-paths/option-values word))))))))))

(defn ^{:stratum 1} option-refused?
  "True when a word of helper command `words` is one of `programs`, by
   its name or its resolved path in `paths`, and a later word is an
   option `refused-option?` holds for. It is refused as an interpreter
   given a code option is."
  [programs refused-option? words paths]
  (boolean (some (fn [[i w p]] (and (interpreter? programs w p)
                                    (some refused-option? (drop (inc i) words))))
                 (map vector (range) words paths))))

(defn ^{:stratum 1} ssh-refused?
  "True when a word of helper command `words` is ssh (:ssh-programs, by
   its name or its resolved path in `paths`) and a later option cluster
   uses one of :ssh-refused-options, such as -F, which names a config
   file, or gives -o a setting whose key, in any case, is not one of
   :ssh-config-keys, or a :path one whose value is `helper-paths/inside?`
   the worktree or a git dir. A cluster is read as ssh reads it: its
   letters in turn (`helper-paths/cluster-letters`) up to one of
   :ssh-argument-options, which takes the rest of the word or else the
   next word. A setting is `Key=value`, or `Key` with its value in the
   next word, which is then read as an option too."
  [{:keys [ssh-programs ssh-refused-options ssh-argument-options ssh-config-keys] :as ctx} words paths]
  (let [cluster-refused?
        (fn [args]
          (loop [args (seq args)]
            (when-let [[a & others] args]
              (let [letters (str (helper-paths/cluster-letters a))
                    i (first (keep-indexed #(when (ssh-argument-options %2) %1) letters))
                    tail (when i (subs a (+ 2 i)))
                    [arg after] (if (seq tail) [tail others] [(first others) (next others)])
                    [k v] (str/split (str arg) #"=" 2)
                    kind (get ssh-config-keys (str/lower-case k))]
                (cond
                  (some ssh-refused-options (subs letters 0 (if i (inc i) (count letters)))) true
                  (nil? i) (recur others)
                  (not= \o (nth letters i)) (recur after)
                  (nil? kind) true
                  (and (= :path kind) (helper-paths/inside? ctx (str (or v (first after))))) true
                  :else (recur after))))))]
    (boolean (some (fn [[i w p]] (and (interpreter? ssh-programs w p) (cluster-refused? (drop (inc i) words))))
                   (map vector (range) words paths)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} refused?
  "True when the fix loop may not run with config key `k` set to `value`,
   read in context `ctx` (`context`): an ext:: transport; a remote's vcs,
   whose value names the remote helper git runs; an alias named
   credential-<name>, which git runs when it finds no git-credential-<name>;
   a non-shell alias whose arguments (`alias-words`), which git takes as its
   own, include one of :git-options or a word naming a path inside the
   worktree or a git dir (`inside-word?`), or that git cannot split; a value
   that starts with `!` for a program key that is not a `bang-key?`, for
   which the `!` is part of a path in the worktree; or a program key whose
   command, after an alias's or credential helper's `!`, is shell syntax,
   names a program that does not resolve to a file outside the worktree and
   its git dirs, or one named by a path that is inside them as written
   (`helper-paths/inside?`), so every relative path; runs an interpreter
   that could load worktree code (`interpreter-refused?`, given every word
   with the program it resolves to); runs git given one of :git-options
   (`option-of?`): `-c` and `--config-env` set a config key, so a program
   key, for that git, and `--exec-path` the directory it runs its own
   programs from; runs ssh with -F or an -o setting it is not left to run
   with (`ssh-refused?`); has a word that is a project runner; or has a word
   naming a path inside them (`inside-word?`). A blank value runs nothing; a
   git boolean where git takes one is not a command, and a send-email SMTP
   server that is not a path, starting with `/` or `~`, is a host."
  [ctx k value]
  (let [k (str k)
        bang? (str/starts-with? (str/trim (str value)) "!")
        [program & args] (words value)]
    (cond
      (ext-transport? k value)                    true
      (re-matches #"(?s)remote\..*\.vcs" k)       true
      (str/starts-with? k "alias.credential-")    true
      (not (program-key? k))                      false
      (and bang? (not (bang-key? k)))             true
      (and (re-matches #"(?s)sendemail\.(.*\.)?smtpserver" k) (not (re-find #"^\s*[/~]" (str value)))) false
      (and (str/starts-with? k "alias.") (not bang?))
      (if-let [args (alias-words value)]
        (or (option-refused? (:git-programs ctx) (partial option-of? (:git-options ctx)) (cons "git" args) (repeat nil))
            (boolean (some (partial inside-word? ctx) args)))
        true)
      (or (nil? program) (switch-value? k value)) false
      (shell-syntax? value)                       true
      :else
      (let [resolved (helper-paths/program-path ctx (credential-lookup? k value) program)
            paths (cons resolved (map (partial helper-paths/program-path ctx false) args))]
        (or (nil? resolved)
            (helper-paths/under? (:roots ctx) resolved)
            (and (path-word? program) (helper-paths/inside? ctx program))
            (interpreter-refused? ctx (cons program args) paths)
            (option-refused? (:git-programs ctx) (partial option-of? (:git-options ctx)) (cons program args) paths)
            (ssh-refused? ctx (cons program args) paths)
            (boolean (some (fn [[w p]] (interpreter? (:project-runners ctx) w p))
                           (map vector (cons program args) paths)))
            (boolean (some (partial inside-word? ctx) args)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refused? (context "." [".git"] (into {} (System/getenv)) nil) "filter.lfs.process" "git-lfs filter-process")
  :leave-this-here)
