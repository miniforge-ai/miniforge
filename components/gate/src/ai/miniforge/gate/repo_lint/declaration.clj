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
(ns ai.miniforge.gate.repo-lint.declaration
  "What a repository declares for the :repo-lint gate, and which changed
   files each declared linter is given.

   The declaration is `:repo-lint/linters` in the repo-local config,
   `.miniforge/config.edn` (N9 §4.1), read at the task's base commit and
   never from the worktree. The agent under the gate writes the worktree,
   and a declaration it could rewrite is a check it could switch off, the
   same reason task worktrees commit hook-free.

   The changed files are every path the worktree adds, copies, modifies,
   renames or changes the type of (a symlink that became a file) against that
   base, committed or not, plus untracked files git does not ignore: a
   retry's earlier attempts are already committed."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface.file :as config-file]
            [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.schema.interface :as schema]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "The repo-local config file, relative to the repository root (N9 §4.1)."
  ".miniforge/config.edn")

(def ^{:stratum 0} Linter
  "One declared linter: the extensions of the changed files it is given,
   and the argv it runs from the repository root with those paths
   appended. Exit 0 passes; anything else denies with its output."
  [:map {:closed true}
   [:id :keyword]
   [:extensions [:vector {:min 1} [:string {:min 1}]]]
   [:command [:vector {:min 1} [:string {:min 1}]]]
   [:timeout-ms {:optional true} pos-int?]])

(defn- ^{:stratum 0} extension
  "The text after PATH's last dot in its file name, or nil."
  [path]
  (let [file-name (peek (str/split path #"/"))
        dot       (str/last-index-of file-name ".")]
    (when (and dot (pos? dot))
      (subs file-name (inc dot)))))

(defn- ^{:stratum 0} nul-separated
  "The non-blank entries of git's -z output."
  [out]
  (remove str/blank? (str/split (str out) #"\u0000")))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Linters
  "The `:repo-lint/linters` value."
  [:vector Linter])

(defn ^{:stratum 1} changed-paths
  "Every path the checkout changed against BASE (see the ns doc), sorted,
   or nil when git cannot list them."
  [ctx base]
  (let [tracked   (git-change/run ctx (git-change/git-argv "diff" "-z" "--name-only"
                                                           "--diff-filter=ACMRT" base "--"))
        untracked (git-change/run ctx (git-change/git-argv "ls-files" "-z" "--others"
                                                           "--exclude-standard"))]
    (when (and tracked untracked)
      (vec (sort (distinct (concat (nul-separated tracked) (nul-separated untracked))))))))

(defn ^{:stratum 1} linter-paths
  "The PATHS whose extension LINTER declares."
  [linter paths]
  (let [extensions (set (get linter :extensions))]
    (filterv #(contains? extensions (extension %)) paths)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} declaration
  "What the config at BASE declares: `{:status :unlisted}` when git cannot
   list BASE, `{:status :absent}` when there is no file, the file is blank
   or comment-only, or it declares no `:repo-lint/linters`, `{:status
   :unreadable}` when the file is there but git cannot read it or it is
   not one EDN map (`config-file/parse-config`), `{:status :invalid :errors e}`
   when the linters fail `Linters`, else `{:status :declared :linters
   [...]}`. Listing first keeps a failed read from passing as no file."
  [ctx base]
  (let [listing (git-change/run ctx (git-change/git-argv "ls-tree" "--name-only" "--full-tree"
                                                         base "--" config-path))
        listed? (not (str/blank? listing))
        text    (when listed? (git-change/base-text ctx base config-path))
        data    (some->> text (config-file/parse-config config-path))
        linters (when (map? data) (get data :repo-lint/linters))
        errors  (when (some? linters) (schema/explain Linters linters))]
    (cond
      (nil? listing)                           {:status :unlisted}
      (not listed?)                            {:status :absent}
      (or (nil? text) (anomaly/anomaly? data)) {:status :unreadable}
      (nil? linters)                           {:status :absent}
      errors                                   {:status :invalid :errors errors}
      :else                                    {:status :declared :linters linters})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (linter-paths {:extensions ["clj" "cljc"]} ["src/a.clj" "README.md" "b.cljc" ".clj"])
  (declaration {:execution/worktree-path "."} "HEAD")
  :leave-this-here)
