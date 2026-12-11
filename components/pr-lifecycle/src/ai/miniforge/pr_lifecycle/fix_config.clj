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
   file in the worktree. It also holds the info/attributes file, which
   can assign a filter, and where the git dir is."
  (:require
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} attributes-path
  "The attributes file in the git dir, as `git rev-parse --git-path`
   takes it: it can assign a filter driver to any path, and it is not in
   the worktree the gates read."
  "info/attributes")

(defn ^{:stratum 0} entries
  "`git config --list -z` output `out` as a map from each key to its
   values in order (nil for a key with no `=`), or nil when `out` is."
  [out]
  (when out
    (reduce (fn [m entry]
              (let [[k v] (str/split entry #"\n" 2)]
                (update m k (fnil conj []) v)))
            {}
            (remove empty? (str/split out #"\u0000")))))

(defn ^{:stratum 0} file-bytes
  "The bytes of the file at `path` as a vector, or nil when there is no
   readable file there."
  [path]
  (try+ (vec (Files/readAllBytes (.toPath (io/file path))))
        (catch Exception _ nil)))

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

(defn ^{:stratum 1} snapshot
  "The git configuration git commands in `worktree-path` run with, read
   with `git-env` as git's whole environment, as the fix loop's own git
   commands are: {:git-dir :common-dir :config :attributes}. :config is
   the entries of `git config --list` with includes expanded, from every
   file git reads (the worktree config's too, when
   extensions.worktreeConfig is set); :attributes is the
   info/attributes file's bytes. A part git cannot read is nil."
  [worktree-path git-env]
  (let [[git-dir common-dir attributes]
        (some-> (fix-head/git-output worktree-path git-env "rev-parse" "--path-format=absolute"
                                     "--git-dir" "--git-common-dir" "--git-path" attributes-path)
                str/split-lines)]
    {:git-dir    git-dir
     :common-dir common-dir
     :config     (entries (fix-head/git-out worktree-path git-env
                                            "config" "--includes" "--list" "-z"))
     :attributes (some-> attributes file-bytes)}))

(defn ^{:stratum 1} changed
  "What differs between snapshots `before` and `after`, as names, never
   values: a credential helper line can hold a secret. The config keys
   whose values differ (`key-name`), then `attributes-path`, then
   git-dir and common-dir when the git dir moved."
  [before after]
  (let [b (:config before)
        a (:config after)]
    (vec (distinct
          (concat (map key-name (filter #(not= (get b %) (get a %))
                                        (distinct (concat (keys b) (keys a)))))
                  (when (not= (:attributes before) (:attributes after)) [attributes-path])
                  (for [k [:git-dir :common-dir]
                        :when (not= (get before k) (get after k))]
                    (name k)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (snapshot "." (into {} (System/getenv)))
  (changed {:config {"core.bare" ["false"]}}
           {:config {"core.bare" ["false"] "url.https://u:p@host/.insteadof" ["x"]}})
  ;; => ["url.*.insteadof"]
  :leave-this-here)
