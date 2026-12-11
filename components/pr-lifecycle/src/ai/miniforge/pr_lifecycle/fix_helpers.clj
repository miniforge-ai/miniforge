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
   (java.io File InputStream)
   (java.nio.file FileSystems Files LinkOption)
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

(defn ^{:stratum 0} url-helper
  "The remote helper, `git-remote-<name>`, git runs for `url`, or nil:
   `<transport>::<address>`, or `<scheme>://...` with a scheme not in
   `native-schemes`, the ones git handles itself. Both names are taken as
   written, as git takes them: it compares schemes case-sensitively, so
   `SSH://` runs `git-remote-SSH`. A name starts with a letter or digit,
   as in git's `is_urlschemechar`."
  [native-schemes url]
  (let [url (str url)
        [_ transport] (re-matches #"(?s)([A-Za-z0-9][A-Za-z0-9+.-]*)::.*" url)
        [_ scheme] (re-matches #"(?s)([A-Za-z0-9][A-Za-z0-9+.-]*)://.*" url)]
    (some->> (or transport (when-not (contains? native-schemes scheme) scheme))
             (str "git-remote-"))))

(defn ^{:stratum 0} rewritten-urls
  "The URLs git can make of `url` with `rewrites`, pairs of an insteadOf
   or pushInsteadOf prefix and its base: the base and the rest of `url`,
   for every prefix `url` starts with. Git uses only the longest prefix;
   all are returned, so the URL git uses is among them."
  [rewrites url]
  (for [[prefix base] rewrites
        :when (str/starts-with? (str url) (str prefix))]
    (str base (subs (str url) (count (str prefix))))))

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

(defn ^{:stratum 0} ssh-includes
  "The paths the Include lines of ssh configuration `text` name, as
   written: the words after the keyword, which may be followed by `=` and
   is read in any case, double quotes removed, up to one that starts a
   comment."
  [text]
  (for [line (str/split-lines (str text))
        :let [args (second (re-matches #"(?i)\s*include\s*(?:=\s*|\s)(.*)" line))]
        :when args
        word (take-while #(not (str/starts-with? % "#"))
                         (map #(str/replace % "\"" "") (re-seq #"\"[^\"]*\"|[^\s\"]+" args)))
        :when (not (str/blank? word))]
    word))

(defn ^{:stratum 0} glob-paths
  "The paths `pattern` names that exist, its `*`, `?` and `[` wildcards
   matched in any component, as ssh's Include matches them; a relative
   pattern is taken from directory `base`."
  [base pattern]
  (->> (str/split (if (str/starts-with? pattern "/") pattern (str base "/" pattern)) #"/")
       (remove str/blank?)
       (reduce (fn [paths part]
                 (if (re-find #"[*?\[]" part)
                   (let [matcher (.getPathMatcher (FileSystems/getDefault) (str "glob:" part))]
                     (for [p paths
                           ^File child (or (.listFiles (io/file p)) [])
                           :when (.matches matcher (.getFileName (.toPath child)))]
                       (str child)))
                   (map #(str (io/file % part)) paths)))
               ["/"])
       (filter #(.exists (io/file %)))))

(defn ^{:stratum 0} text-of
  "The text of regular file `path`, or nil when it is not one, holds more
   than `limit` bytes, or cannot be read: a FIFO or a device could block
   or never end, and a larger file is not held in memory."
  [limit path]
  (try+
   (when (Files/isRegularFile (.toPath (io/file path)) (make-array LinkOption 0))
     (with-open [^InputStream in (io/input-stream (io/file path))]
       (let [^bytes bytes (.readNBytes in (int (inc limit)))]
         (when (<= (alength bytes) limit) (String. bytes "UTF-8")))))
   (catch Exception _ nil)))

(defn ^{:stratum 0} ssh-config-options
  "The configuration files ssh command `words` selects with -F, as
   written. Options are read as ssh's getopt reads them, up to `--`: in a
   word of one-letter options, the first letter of `arg-letters` takes the
   rest of the word as its argument, or the next word when nothing is
   left, so `-F x`, `-Fx`, `-vF x` and `-vFx` select x, and `-o -F` does
   not."
  [arg-letters words]
  (loop [[w & more] words
         found []]
    (cond
      (or (nil? w) (= "--" w)) found
      (not (re-matches #"-[^-].*" w)) (recur more found)
      :else
      (let [letters (subs w 1)
            i (first (keep-indexed (fn [i c] (when (str/includes? arg-letters (str c)) i)) letters))]
        (if (nil? i)
          (recur more found)
          (let [arg (subs letters (inc i))
                [value more] (if (str/blank? arg) [(first more) (rest more)] [arg more])]
            (recur more (cond-> found (and value (= \F (nth letters i))) (conj value)))))))))

(defn ^{:stratum 0} refused-remote-helper?
  "True when remote helper `program` is one the fix loop never runs in
   context `ctx` (:refused-remote-helpers), compared in any case."
  [ctx program]
  (contains? (:refused-remote-helpers ctx) (str/lower-case (str program))))

(defn ^{:stratum 0} path-candidates
  "Every entry named `n` on git's exec path and PATH in context `ctx`,
   a link included whether or not it resolves: a file git or the shell
   could run as `n`. A relative entry is taken from the worktree, where
   git resolves it."
  [{:keys [worktree path exec-path]} n]
  (filter #(Files/exists (.toPath ^File %) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
          (map #(if (str/starts-with? % "/") (io/file % n) (io/file worktree % n))
               (remove nil? (cons exec-path path)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} context
  "What the checks read for the worktree at `worktree-path`: its real
   path (its absolute path when it does not exist), the real paths of it
   and its git dirs `git-dirs` (`roots`), the home directory and the PATH
   entries of `git-env`, git's exec path `exec-path` (nil when unknown),
   the interpreters, code options and :implicit-programs of
   `helper-rules`, the configuration files ssh and gpg read
   (:ssh-configs, each with the directory a relative Include is taken
   from, :ssh-include-depth, :ssh-command-keys and :ssh-arg-options, for
   an -F option, and :gnupg-home, GNUPGHOME when `git-env`
   sets it, and :max-config-bytes, the most of one read), the URL schemes
   git handles without a remote helper (:native-schemes) and the remote
   helpers the fix loop never runs (:refused-remote-helpers), the values
   in `git-env` of its :env-programs (:env), :unsafe-path?, true when a
   PATH entry is empty or relative, which git and its helpers resolve in
   the worktree they run in, or lies in the worktree or a git dir: a
   program found there, git's default ssh and gpg included, is one a
   session can write; and :unsafe-exec-path?, true when the exec path
   is relative, which git also resolves in the worktree, or lies there,
   since git runs its own programs from it."
  [worktree-path git-dirs git-env exec-path]
  (let [roots (vec (keep real-path (remove nil? (cons worktree-path git-dirs))))
        path  (str/split (str (get git-env "PATH")) #":" -1)
        home  (or (get git-env "HOME") (System/getProperty "user.home"))]
    {:interpreters (mapv re-pattern (:fix-helpers/interpreters @helper-rules))
     :ssh-configs  (into {} (map (fn [[f base]] [(expand-home home f) (expand-home home base)]))
                         (:fix-helpers/ssh-configs @helper-rules))
     :ssh-include-depth (:fix-helpers/ssh-include-depth @helper-rules)
     :ssh-command-keys (set (:fix-helpers/ssh-command-keys @helper-rules))
     :ssh-arg-options (:fix-helpers/ssh-arg-options @helper-rules)
     :native-schemes (set (:fix-helpers/native-schemes @helper-rules))
     :refused-remote-helpers (set (map str/lower-case (:fix-helpers/refused-remote-helpers @helper-rules)))
     :max-config-bytes (:fix-helpers/max-config-bytes @helper-rules)
     :gnupg-home   (or (get git-env "GNUPGHOME") (expand-home home (:fix-helpers/gnupg-home @helper-rules)))
     :code-options (:fix-helpers/code-options @helper-rules)
     :stdin-roots  (:fix-helpers/stdin-roots @helper-rules)
     :implicit-programs (:fix-helpers/implicit-programs @helper-rules)
     :env-programs (:fix-helpers/env-programs @helper-rules)
     :env          (select-keys git-env (keys (:fix-helpers/env-programs @helper-rules)))
     :unsafe-exec-path? (boolean (and exec-path (or (not (str/starts-with? exec-path "/"))
                                                    (under? roots (real-path exec-path)))))
     :worktree     (or (real-path worktree-path) (.getAbsolutePath (io/file (str worktree-path))))
     :roots        roots
     :home         home
     :path         path
     :exec-path    exec-path
     :unsafe-path? (boolean (some #(or (not (str/starts-with? % "/")) (under? roots (real-path %))) path))}))

(defn ^{:stratum 1} program-entries
  "The entries of config `entries` whose key is a `program-key?`, by key."
  [entries]
  (into (sorted-map) (filter (comp program-key? key)) entries))

(defn ^{:stratum 1} remote-helpers
  "The remote helpers config `entries` select in context `ctx`, sorted;
   git runs each by name, as it runs the :implicit-programs. A remote's
   vcs names `git-remote-<vcs>` as written. A remote's URL or push URL
   names its `url-helper`, as written and as each insteadOf or
   pushInsteadOf rule rewrites it (`rewritten-urls`), since a rule can
   join a prefix and the rest of a URL into a `<transport>::` name."
  [ctx entries]
  (let [values-of (fn [re] (for [[k values] entries :when (re-matches re (str k)) v values] v))
        rewrites (for [[k values] entries
                       :let [[_ base] (re-matches #"(?is)url\.(.+)\.(?:insteadof|pushinsteadof)" (str k))]
                       :when base
                       prefix values]
                   [prefix base])
        urls (values-of #"(?s)remote\..+\.(?:url|pushurl)")]
    (into (sorted-set)
          (concat (map #(str "git-remote-" %) (values-of #"(?s)remote\..+\.vcs"))
                  (keep #(url-helper (:native-schemes ctx) %)
                        (concat urls (mapcat #(rewritten-urls rewrites %) urls)))))))

(defn ^{:stratum 1} program-path
  "The real path of the program `word` names, the first word of a helper
   command, as git finds it: for a credential helper that is neither a
   `!` command nor an absolute path (`credential?`), only
   `git-credential-<word>`, never `<word>` itself; otherwise `~`
   expanded, an absolute path as it is, a path with a `/` from the
   worktree, which is the directory git runs helpers in, and a bare name.
   A name is looked up on git's exec path, then PATH, as the first
   regular file this process may execute, which the shell runs, when it
   is also the first with its owner execute bit, which git's own lookup
   runs (`owner-executable?`): a file either skips does not hide the one
   that runs. Nil when it resolves to no file, when the two lookups pick
   different files, and for a name when PATH is unsafe (`context`), since
   a session could put the program there."
  [{:keys [worktree home path exec-path unsafe-path?]} credential? word]
  (let [on-path (fn [n]
                  (when-not unsafe-path?
                    (let [files (filter #(.isFile ^File %)
                                        (map #(io/file % n) (remove nil? (cons exec-path path))))
                          run (first (filter #(.canExecute ^File %) files))]
                      (when (= run (first (filter owner-executable? files)))
                        (some-> run real-path)))))]
    (if (and credential? (not (str/starts-with? word "/")))
      (on-path (str "git-credential-" word))
      (when-let [w (expand-home home word)]
        (cond
          (str/starts-with? w "/") (real-path w)
          (str/includes? w "/")    (real-path (io/file worktree w))
          :else                    (on-path w))))))

(defn ^{:stratum 1} ssh-config-files
  "The real paths of the ssh configuration files in context `ctx`: each
   of :ssh-configs that exists, and each file their Include lines name
   (`ssh-includes`, `glob-paths`), `~` expanded and a relative path taken
   from the directory :ssh-configs gives its root file, nested up to
   :ssh-include-depth levels, ssh's own limit. A file is read for its
   Includes only up to :max-config-bytes (`text-of`); a larger one is
   listed, and its digest refuses the fix (`fix-config/helper-files`)."
  [{:keys [home ssh-configs ssh-include-depth max-config-bytes]}]
  (loop [level ssh-configs
         depth 0
         found #{}]
    (let [files (distinct (for [[p base] level
                                :let [real (real-path p)]
                                :when (and real (.isFile (io/file real)) (not (found real)))]
                            [real base]))]
      (if (or (empty? files) (> depth ssh-include-depth))
        found
        (recur (for [[real base] files
                     word (ssh-includes (text-of max-config-bytes real))
                     :let [w (expand-home home word)]
                     :when w
                     p (glob-paths base w)]
                 [p base])
               (inc depth)
               (into found (map first) files))))))

(defn ^{:stratum 1} gnupg-config-files
  "The real paths of the `.conf` files in :gnupg-home of context `ctx`,
   which gpg, gpgsm and gpg-agent read."
  [{:keys [gnupg-home]}]
  (set (keep #(when (and (str/ends-with? (.getName ^File %) ".conf") (.isFile ^File %)) (real-path %))
             (.listFiles (io/file (str gnupg-home))))))

(defn ^{:stratum 1} interpreter-refused?
  "True when a word of a helper command, `words`, is an interpreter or
   launcher of `ctx` (`context`), by its name or by its resolved path in
   `paths` (in the same order, nil where a word resolves to nothing),
   and the words after the first such word could load worktree code: one
   is a code option (`code-option?`) or `-`, the stdin script operand;
   none names a script, so it reads code from stdin (a filter's stdin is
   the file); or one that is not an option is not an absolute path
   resolving outside the worktree and its git dirs, such as %f, which git
   fills in with a worktree file, or is one under the stdin roots, such
   as /dev/stdin. Git
   runs helpers in the worktree, so `node x` can load x.js and `python -m
   mod` a module from there without naming an existing path. Every word
   is searched, not only the first, so a launcher not on the list, such
   as `stdbuf -o0 python3 -m mod`, is no way around it."
  [{:keys [interpreters code-options stdin-roots roots home]} words paths]
  (let [at (first (keep-indexed (fn [i [w p]] (when (interpreter? interpreters w p) i))
                                (map vector words paths)))
        args (drop (inc (or at 0)) words)
        plain (remove #(str/starts-with? % "-") args)]
    (boolean
     (and at
          (or (some (partial code-option? code-options) args)
              (some #{"-"} args)
              (empty? plain)
              (some (fn [arg]
                      (let [w (expand-home home arg)
                            p (when (and w (str/starts-with? w "/")) (real-path w))]
                        (or (nil? p) (under? roots p)
                            (under? stdin-roots w) (under? stdin-roots p))))
                    plain))))))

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
   `value`, read in context `ctx` (`context`): an ext:: transport; an
   alias named credential-<name>, which git runs when it finds no
   git-credential-<name>; or a program key, an alias only as a `!`
   command, whose value is shell syntax, names a program that does not
   resolve outside the worktree and its git dirs, runs an interpreter
   that could load worktree code (`interpreter-refused?`, given every
   word with the program it resolves to), or has a word naming a file
   inside them. A blank value runs nothing; a git boolean where git takes one is
   not a command."
  [ctx k value]
  (let [k (str k)
        bang? (str/starts-with? (str/trim (str value)) "!")
        [program & args] (words value)]
    (cond
      (ext-transport? k value)                    true
      (str/starts-with? k "alias.credential-")    true
      (not (program-key? k))                      false
      (and (str/starts-with? k "alias.") (not bang?)) false
      (or (nil? program) (switch-value? k value)) false
      (shell-syntax? value)                       true
      :else
      (let [resolved (program-path ctx (credential-lookup? k value) program)
            paths (cons resolved (map (partial program-path ctx false) args))]
        (or (nil? resolved)
            (under? (:roots ctx) resolved)
            (interpreter-refused? ctx (cons program args) paths)
            (boolean (some (partial inside-word? ctx) args)))))))

(defn ^{:stratum 2} implicit-inside?
  "True when `program`, one git runs by name when the config names none
   (`context`'s :implicit-programs), resolves (`program-path`) to a file
   in the worktree or a git dir, as through a link in a PATH directory
   outside them; and, failing closed, when it resolves to none while a
   candidate for it exists (`path-candidates`), so a lookup this check
   cannot follow is refused. Not for an unsafe PATH, which refuses every
   name and is named itself."
  [ctx program]
  (if-let [resolved (program-path ctx false program)]
    (under? (:roots ctx) resolved)
    (and (not (:unsafe-path? ctx)) (boolean (seq (path-candidates ctx program))))))

(defn ^{:stratum 2} config-files
  "The real paths of the configuration files the implicit programs read in
   context `ctx`: ssh's (`ssh-config-files`) and gpg's
   (`gnupg-config-files`). Ssh's include the files an ssh command selects
   with -F (`ssh-config-options`), in config `entries` (:ssh-command-keys)
   or in the environment variables that stand for those keys, and what
   their Includes name, a relative one taken from ~/.ssh as ssh takes it
   in a file given on its command line. A session that adds a
   ProxyCommand or a program option there would have git's next ssh or
   gpg run it."
  [{:keys [home worktree ssh-command-keys env env-programs] :as ctx} entries]
  (let [commands (concat (mapcat #(get entries %) ssh-command-keys)
                         (for [[var value] env :when (ssh-command-keys (get env-programs var))] value))
        selected (for [command commands
                       f (ssh-config-options (:ssh-arg-options ctx) (words command))
                       :let [x (expand-home home f)]
                       :when x]
                   [(if (str/starts-with? x "/") x (str (io/file worktree x))) (expand-home home "~/.ssh")])]
    (into (ssh-config-files (update ctx :ssh-configs merge (into {} selected)))
          (gnupg-config-files ctx))))

(defn ^{:stratum 2} named-files
  "The real paths of the regular files that helper command `value` of
   config key `k` runs or names in context `ctx` (`context`): its program,
   resolved as `refused?` resolves it, and each other word that names an
   existing file, as written, without an option prefix (`option-value`),
   or after an `=`, with `~` expanded and a relative path taken from the
   worktree. What the helper runs is their bytes; a file outside the
   worktree that this process can write, a session can rewrite too,
   through a hard link from the worktree if not by its path. Empty for a
   blank value, a git boolean and an alias that is not a `!` command."
  [{:keys [worktree home] :as ctx} k value]
  (let [k (str k)
        [program & args] (words value)
        file (fn [w]
               (when-let [x (expand-home home w)]
                 (when-let [p (real-path (if (str/starts-with? x "/") x (io/file worktree x)))]
                   (when (.isFile (io/file p)) p))))]
    (if (or (nil? program) (switch-value? k value)
            (and (str/starts-with? k "alias.") (not (str/starts-with? (str/trim (str value)) "!"))))
      #{}
      (into (set (keep file (remove nil? [(program-path ctx (credential-lookup? k value) program)])))
            (comp (mapcat (fn [w] (let [s (option-value w)] [w s (second (str/split s #"=" 2))])))
                  (remove str/blank?)
                  (keep file))
            args))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refused? (context "." [".git"] (into {} (System/getenv)) nil) "filter.lfs.process" "git-lfs filter-process")
  :leave-this-here)
