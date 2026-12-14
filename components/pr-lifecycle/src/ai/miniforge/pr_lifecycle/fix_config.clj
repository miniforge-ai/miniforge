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
   disk. It also names the entries the fix loop may not run with
   (`worktree-helpers`, `fix-helpers`), and digests the files the
   helpers run or name (`helper-files`): an unchanged command does not
   mean an unchanged program."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-helpers :as fix-helpers]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io InputStream)
   (java.nio.file Files LinkOption)
   (java.security MessageDigest)))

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
  "The SHA-256 of the bytes of the file at `path`, as hex; nil when
   nothing is there; :unreadable when, links followed, it is not a regular
   file (a FIFO, a device, a directory), cannot be read, or holds more
   than `limit` bytes, by default :fix-helpers/max-digest-bytes, since
   reading one could block or not end. The bytes are streamed into the
   digest, never decoded or held whole: a helper program can be megabytes
   of machine code."
  ([path] (file-digest path (:fix-helpers/max-digest-bytes @fix-helpers/helper-rules)))
  ([path limit]
   (let [p (.toPath (io/file path))]
     (cond
       (not (Files/exists p (make-array LinkOption 0)))          nil
       (or (not (Files/isRegularFile p (make-array LinkOption 0)))
           (> (Files/size p) limit))                             :unreadable
       :else
       (try+
        (let [digest (MessageDigest/getInstance "SHA-256")
              buffer (byte-array 65536)]
          (with-open [^InputStream in (io/input-stream (io/file path))]
            (loop [total 0]
              (let [n (.read in buffer)]
                (cond
                  (> total limit) :unreadable
                  (pos? n) (do (.update digest buffer 0 n) (recur (+ total n)))
                  ;; Not java.util.HexFormat, which Babashka does not have.
                  :else (apply str (map #(format "%02x" %) (.digest digest))))))))
        (catch Exception _ :unreadable))))))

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} worktree-helpers
  "The key names (`key-name`) of the entries of config `entries` the fix
   loop may not run with in context `ctx` (`fix-helpers/refused?`); PATH
   or GIT_EXEC_PATH when the PATH or exec path git runs with is unsafe
   (`fix-helpers/context`); each environment variable naming a
   command git runs (`:env-programs`) whose value its config key would
   refuse; and each program git runs by name, when the config names none
   (`:implicit-programs`) or as a remote helper it selects
   (`fix-helpers/remote-helpers`), that resolves into the worktree or a
   git dir (`fix-helpers/implicit-inside?`) or is a remote helper the fix
   loop never runs (`fix-helpers/refused-remote-helper?`), sorted; nil
   when `entries` is."
  [entries ctx]
  (when entries
    (->> entries
         (filter (fn [[k values]] (some #(fix-helpers/refused? ctx k %) values)))
         (map (comp key-name key))
         (concat (when (:unsafe-path? ctx) ["PATH"])
                 (when (:unsafe-exec-path? ctx) ["GIT_EXEC_PATH"])
                 (for [[var value] (:env ctx)
                       :when (fix-helpers/refused? ctx (get-in ctx [:env-programs var]) value)]
                   var)
                 (filter #(or (fix-helpers/refused-remote-helper? ctx %) (fix-helpers/implicit-inside? ctx %))
                         (concat (:implicit-programs ctx) (fix-helpers/remote-helpers ctx entries))))
         distinct
         sort
         vec)))

(defn ^{:stratum 1} helper-files
  "One digest of the files the helpers of config `entries` run or name
   (`fix-helpers/named-files`), with those of the environment's helper
   commands (`:env-programs`), the programs git runs by name
   (`:implicit-programs`, `fix-helpers/remote-helpers`) and the
   configuration files those read
   (`fix-helpers/config-files`, digested up to :max-config-bytes), in
   context `ctx`: each file's real path and the digest of its bytes,
   sorted, joined by NUL. A session that rewrites one of them, through a
   hard link or by its path, adds or removes one, or puts another file
   first on PATH, changes it. :unreadable when one is not a regular file
   or is too large to digest (`file-digest`): its digest would not change
   when a session rewrites it. Nil when `entries` is, or no helper names
   a file."
  [entries ctx]
  (when entries
    (let [paths (into (sorted-set)
                      (concat (for [[k values] (fix-helpers/program-entries entries)
                                    value values
                                    path (fix-helpers/named-files ctx k value)]
                                path)
                              (for [[var value] (:env ctx)
                                    path (fix-helpers/named-files ctx (get-in ctx [:env-programs var]) value)]
                                path)
                              (keep #(fix-helpers/program-path ctx false %)
                                    (concat (:implicit-programs ctx) (fix-helpers/remote-helpers ctx entries)))))
          configs (fix-helpers/config-files ctx entries)
          digests (into (sorted-map)
                        (concat (map (fn [p] [p (file-digest p)]) paths)
                                (map (fn [p] [p (file-digest p (:max-config-bytes ctx))]) configs)))]
      (cond
        (empty? digests)                    nil
        (some #{:unreadable} (vals digests)) :unreadable
        :else (mf-config/sha256-hex (str/join "\u0000" (mapcat (fn [[p d]] [p (str d)]) digests)))))))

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
   named, and no value is kept. Nil when `entries` is. The digested text
   is the key and each value, `=` before a value and `-` for none,
   joined by NUL, which no key or value holds: not printed, so the
   caller's printer settings (`*print-length*`) cannot shorten it."
  [entries]
  (when entries
    (update-vals (reduce-kv (fn [m k values]
                              (update m (key-name k) (fnil conj [])
                                      (mf-config/sha256-hex
                                       (str/join "\u0000" (cons k (map #(if (nil? %) "-" (str "=" %)) values))))))
                            {} entries)
                 (comp vec sort))))

(defn ^{:stratum 1} key-order
  "The SHA-256 of the keys of `git config --show-scope --list -z` output
   `out` in the order git lists them, `command-scope` entries left out;
   nil when `out` is. `fingerprint` keeps the order of each key's values,
   not that of different keys, which git reads too: of two insteadOf
   rules whose prefixes match a URL to the same length, the first listed
   wins."
  [out]
  (when out
    (mf-config/sha256-hex
     (str/join "\u0000" (for [[scope entry] (partition 2 (remove empty? (str/split out #"\u0000")))
                              :when (not= command-scope scope)]
                          (first (str/split entry #"\n" 2)))))))

(defn ^{:stratum 1} changed
  "What differs between snapshots `before` and `after`, as names: the
   config key names whose entries differ, sorted, then
   `attributes-path`, then config-order when only the order of the keys
   differs, then attributes-file, git-dir, common-dir, worktree-helpers
   and helper-files."
  [before after]
  (let [b (:config before)
        a (:config after)]
    (vec (concat (filter #(not= (get b %) (get a %)) (sort (distinct (concat (keys b) (keys a)))))
                 (when (not= (:attributes before) (:attributes after)) [attributes-path])
                 (when (and (= b a) (not= (:config-order before) (:config-order after))) ["config-order"])
                 (for [k [:attributes-file :git-dir :common-dir :worktree-helpers :helper-files]
                       :when (not= (get before k) (get after k))]
                   (name k))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} snapshot
  "The git configuration git commands in `worktree-path` run with, read
   with `git-env` as git's whole environment, as the fix loop's own git
   commands are: {:git-dir :common-dir :config :attributes
   :attributes-file :worktree-helpers :helper-files :config-order}.
   :config is the `fingerprint` of the entries of `git config --list`
   with includes expanded, from every file git reads (the worktree
   config's too, when extensions.worktreeConfig is set), and
   :config-order the digest of their keys in order (`key-order`).
   :attributes is the digest of the info/attributes file, and
   :attributes-file of the file core.attributesFile names, else the
   user's (`user-attributes-path`). :worktree-helpers names the entries
   the fix loop may not run with (`worktree-helpers`), and :helper-files
   is the digest of the files the helpers run or name (`helper-files`),
   both read with git's exec path and `git-env`'s HOME and PATH. None of
   these git commands runs a program the config names. A part git cannot
   read is nil; an attributes file that is not a regular file, or too
   large to read, is :unreadable (`file-digest`), and so are the helper
   files when one of them is (`helper-files`)."
  [worktree-path git-env]
  (let [[git-dir common-dir attributes]
        (some-> (fix-head/git-output worktree-path git-env "rev-parse" "--path-format=absolute"
                                     "--git-dir" "--git-common-dir" "--git-path" attributes-path)
                str/split-lines)
        named (fix-head/git-output worktree-path git-env "config" "--includes" "--type=path"
                                   "--get" "core.attributesFile")
        out (fix-head/git-out worktree-path git-env "config" "--show-scope" "--includes" "--list" "-z")
        listed (entries out)
        ctx (fix-helpers/context worktree-path [git-dir common-dir] git-env
                                 (fix-head/git-output worktree-path git-env "--exec-path"))]
    {:git-dir          git-dir
     :common-dir       common-dir
     :config           (fingerprint listed)
     :config-order     (key-order out)
     :worktree-helpers (worktree-helpers listed ctx)
     :helper-files     (helper-files listed ctx)
     :attributes       (some-> attributes file-digest)
     :attributes-file  (some-> (if named (worktree-file worktree-path named) (user-attributes-path git-env))
                               file-digest)}))

(defn ^{:stratum 2} helper-values
  "The program keys (`fix-helpers/program-key?`) of the git configuration in
   `worktree-path`, read with `git-env`, with their values, by key; nil
   when git cannot read it. Held in memory only: a value can hold a
   secret."
  [worktree-path git-env]
  (some-> (fix-head/git-out worktree-path git-env "config" "--show-scope" "--includes" "--list" "-z")
          entries
          fix-helpers/program-entries))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (snapshot "." (into {} (System/getenv)))
  (changed {:config (fingerprint {"core.bare" ["false"]})}
           {:config (fingerprint {"core.bare" ["false"] "url.https://u:p@host/.insteadof" ["x"]})})
  ;; => ["url.*.insteadof"]
  :leave-this-here)
