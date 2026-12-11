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
(ns ai.miniforge.pr-lifecycle.fix-config
  "The git configuration the fix loop's git commands run with. A fix
   session can write it: `core.sshCommand`, a credential helper or a
   filter driver set there outlives the session, and the fix loop's
   gates, commit and push would then run it with this process's
   credentials. The fix loop takes a `snapshot` before the first session
   and refuses the fix when one taken after a session, or just before
   the push, differs. A snapshot holds every entry git reads, from the
   repository and worktree config and from the user's and the system's,
   with includes expanded: the session keeps HOME, so its `git config
   --global` reaches the file the push reads, and an include can name a
   file in the worktree. It also holds the attributes files outside the
   worktree, which can assign a filter, and where the git dir is. A
   snapshot holds digests, never values: a credential helper line or an
   insteadOf URL can hold a secret, and `fix-trust` writes snapshots to
   disk. It also names the program keys whose command runs a file a fix
   session can write (`worktree-helpers`): an unchanged command does not
   mean an unchanged program."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} attributes-path
  "The attributes file in the git dir, as `git rev-parse --git-path`
   takes it: it can assign a filter driver to any path, and it is not in
   the worktree the gates read."
  "info/attributes")

(def ^{:stratum 0} user-attributes-file
  "The user's attributes file when core.attributesFile is unset, below
   $XDG_CONFIG_HOME, else below $HOME/.config."
  "git/attributes")

(def ^{:stratum 0} command-scope
  "The scope `git config --show-scope` gives the -c options of the git
   command itself. The fix loop's own git commands pass only
   `git-dir/hooks-disabled-args` there, and `release/local-git-env`
   removes GIT_CONFIG_PARAMETERS and GIT_CONFIG_COUNT, so it holds
   nothing a file or a session can set."
  "command")

(defn ^{:stratum 0} file-digest
  "The SHA-256 of the bytes of the file at `path` (read as ISO-8859-1,
   one char per byte), or nil when there is no readable file there."
  [path]
  (try+ (mf-config/sha256-hex (slurp (io/file path) :encoding "ISO-8859-1"))
        (catch Exception _ nil)))

(defn ^{:stratum 0} worktree-file
  "File `path` as git reads it in `worktree-path`: a relative path is
   read against the worktree."
  [worktree-path path]
  (let [f (io/file path)]
    (if (.isAbsolute f) f (io/file worktree-path path))))

(defn ^{:stratum 0} key-name
  "Config key `k` with its subsection, if it has one, shown as `*`: a
   subsection can be a URL that holds a credential."
  [k]
  (let [first-dot (str/index-of k ".")
        last-dot  (str/last-index-of k ".")]
    (if (and first-dot (< first-dot last-dot))
      (str (subs k 0 first-dot) ".*" (subs k last-dot))
      k)))

;; Helper programs
(defn ^{:stratum 0} program-key?
  "True when config key `k`, as `git config --list` gives it (section
   and name lower-cased), names a program git runs: a filter driver; the
   ssh, askpass, fsmonitor and git proxy commands; a gpg program or ssh
   signing key command; a credential helper; an external diff, diff
   textconv or diff command; a merge driver; a remote's receive-pack or
   upload-pack, which a push or fetch over a local path runs here."
  [k]
  (boolean (re-matches (re-pattern (str/join "|" ["filter\\..+\\.(clean|smudge|process)"
                                                  "core\\.(sshcommand|askpass|fsmonitor|gitproxy)"
                                                  "gpg\\.(.+\\.)?program" "gpg\\.ssh\\.defaultkeycommand"
                                                  "credential\\.(.+\\.)?helper"
                                                  "diff\\.external" "diff\\..+\\.(textconv|command)"
                                                  "merge\\..+\\.driver"
                                                  "remote\\..+\\.(receivepack|uploadpack)"]))
                       (str k))))

(defn ^{:stratum 0} named-paths
  "The words of helper command `value` that name a file: the script an
   `sh`, `bash` or `python` program runs (its first argument that is not
   an option, unless it takes its code from -c or -m), and every word
   with a `/` that is not a URL (the part after `=` for a word that has
   one). Words are split on whitespace, with quotes and a leading `!`
   removed; shell is not parsed."
  [value]
  (let [words (mapv #(str/replace % #"^!|[\"']" "") (str/split (str/trim (str value)) #"\s+"))
        [program & args] words
        script (when (and (re-matches #"sh|bash|python[0-9.]*" (str (last (str/split (str program) #"/"))))
                          (not-any? #{"-c" "-m"} args))
                 (first (remove #(str/starts-with? % "-") args)))]
    (->> words
         (map #(last (str/split % #"=" 2)))
         (filter #(and (str/includes? % "/") (not (str/includes? % "://"))))
         (cons script)
         (remove str/blank?)
         distinct)))

(defn ^{:stratum 0} inside?
  "True when `path`, a file a helper command names, is one a fix session
   can write: a relative path, which git resolves in the worktree, or a
   path under one of `roots`, as written or with its links resolved. A
   path from `~` or a variable is not followed."
  [roots path]
  (cond
    (re-find #"^[~$]" path)           false
    (not (str/starts-with? path "/")) true
    :else (let [f (io/file path)]
            (boolean (some (fn [p] (some #(or (= p %) (str/starts-with? p (str % "/"))) roots))
                           [(str (.normalize (.toPath f))) (.getCanonicalPath f)])))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} program-entries
  "The entries of config `entries` whose key is a `program-key?`, by key."
  [entries]
  (into (sorted-map) (filter (comp program-key? key)) entries))

(defn ^{:stratum 1} worktree-helpers
  "The key names (`key-name`) of the program keys in config `entries`
   with a value that names a file `inside?` `roots`, sorted; nil when
   `entries` is."
  [entries roots]
  (when entries
    (->> entries
         (filter (fn [[k values]]
                   (and (program-key? k)
                        (some #(some (partial inside? roots) (named-paths %)) values))))
         (map (comp key-name key))
         distinct
         sort
         vec)))

(defn ^{:stratum 1} entries
  "`git config --show-scope --list -z` output `out` as a map from each
   key to its values in order (nil for a key with no `=`), leaving out
   `command-scope` entries; nil when `out` is."
  [out]
  (when out
    (reduce (fn [m [scope entry]]
              (if (= command-scope scope)
                m
                (let [[k v] (str/split entry #"\n" 2)]
                  (update m k (fnil conj []) v))))
            {}
            (partition 2 (remove empty? (str/split out #"\u0000"))))))

(defn ^{:stratum 1} user-attributes-path
  "Where git reads the user's attributes when core.attributesFile is
   unset, from `git-env`: $XDG_CONFIG_HOME/git/attributes, else
   $HOME/.config/git/attributes; nil when neither variable is set."
  [git-env]
  (let [xdg  (get git-env "XDG_CONFIG_HOME")
        home (get git-env "HOME")]
    (cond
      (not (str/blank? xdg))  (str (io/file xdg user-attributes-file))
      (not (str/blank? home)) (str (io/file home ".config" user-attributes-file)))))

(defn ^{:stratum 1} fingerprint
  "Config `entries` as each key's `key-name` mapped to the sorted SHA-256
   digests of every key with that name and its values: a change can be
   named, and no value is kept. Nil when `entries` is."
  [entries]
  (when entries
    (update-vals (reduce-kv (fn [m k values]
                              (update m (key-name k) (fnil conj [])
                                      (mf-config/sha256-hex (pr-str [k values]))))
                            {} entries)
                 (comp vec sort))))

(defn ^{:stratum 1} changed
  "What differs between snapshots `before` and `after`, as names: the
   config key names whose entries differ, sorted, then
   `attributes-path`, then attributes-file, git-dir, common-dir and
   worktree-helpers."
  [before after]
  (let [b (:config before)
        a (:config after)]
    (vec (concat (filter #(not= (get b %) (get a %)) (sort (distinct (concat (keys b) (keys a)))))
                 (when (not= (:attributes before) (:attributes after)) [attributes-path])
                 (for [k [:attributes-file :git-dir :common-dir :worktree-helpers]
                       :when (not= (get before k) (get after k))]
                   (name k))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} snapshot
  "The git configuration git commands in `worktree-path` run with, read
   with `git-env` as git's whole environment, as the fix loop's own git
   commands are: {:git-dir :common-dir :config :attributes
   :attributes-file}. :config is the `fingerprint` of the entries of `git
   config --list` with includes expanded, from every file git reads (the
   worktree config's too, when extensions.worktreeConfig is set).
   :attributes is the digest of the info/attributes file, and
   :attributes-file of the file core.attributesFile names, else the
   user's (`user-attributes-path`). :worktree-helpers names the program
   keys whose command runs a file in the worktree or its git dirs
   (`worktree-helpers`). None of these git commands runs a program the
   config names. A part git cannot read is nil."
  [worktree-path git-env]
  (let [[git-dir common-dir attributes]
        (some-> (fix-head/git-output worktree-path git-env "rev-parse" "--path-format=absolute"
                                     "--git-dir" "--git-common-dir" "--git-path" attributes-path)
                str/split-lines)
        named (fix-head/git-output worktree-path git-env "config" "--includes" "--type=path"
                                   "--get" "core.attributesFile")
        listed (entries (fix-head/git-out worktree-path git-env
                                          "config" "--show-scope" "--includes" "--list" "-z"))
        roots (for [p (remove nil? [(str worktree-path) git-dir common-dir])
                    form [(str (.normalize (.toPath (.getAbsoluteFile (io/file p)))))
                          (.getCanonicalPath (io/file p))]]
                form)]
    {:git-dir          git-dir
     :common-dir       common-dir
     :config           (fingerprint listed)
     :worktree-helpers (worktree-helpers listed roots)
     :attributes       (some-> attributes file-digest)
     :attributes-file  (some-> (if named (worktree-file worktree-path named) (user-attributes-path git-env))
                               file-digest)}))

(defn ^{:stratum 2} helper-values
  "The program keys (`program-key?`) of the git configuration in
   `worktree-path`, read with `git-env`, with their values, by key; nil
   when git cannot read it. Held in memory only: a value can hold a
   secret."
  [worktree-path git-env]
  (some-> (fix-head/git-out worktree-path git-env "config" "--show-scope" "--includes" "--list" "-z")
          entries
          program-entries))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (snapshot "." (into {} (System/getenv)))
  (changed {:config (fingerprint {"core.bare" ["false"]})}
           {:config (fingerprint {"core.bare" ["false"] "url.https://u:p@host/.insteadof" ["x"]})})
  ;; => ["url.*.insteadof"]
  :leave-this-here)
