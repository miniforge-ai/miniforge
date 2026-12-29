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
(ns ai.miniforge.gate.lint.declaration
  "What a repository declares for the :lint gate, and which changed
   files each declared linter is given. The :format gate reads its own
   key through `config-at-base` and gives its formatters files the same way.

   The declaration is `:lint/linters` in the repo-local config,
   `.miniforge/config.edn` (N9 §4.1), read at the task's base commit and
   never from the worktree. The agent under the gate writes the worktree,
   and a declaration it could rewrite is a check it could switch off, the
   same reason task worktrees commit hook-free. Beside it,
   `:lint/required? true` makes the lint mandatory: a change must not pass
   with no linter declared, or with a file no declared linter covers.

   The changed files are every path the worktree adds, copies, modifies,
   renames or changes the type of (a symlink that became a file) against that
   base, committed or not, plus untracked files git does not ignore: a
   retry's earlier attempts are already committed. A linter of the whole
   repository is also given the paths the change deletes, since deleting a
   file can break the repository too."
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
   appended. Exit 0 passes; anything else denies with its output. Its
   `:scope` is `:changed-files` (the default) when it reports findings on
   the paths it is given, or `:repository` when it checks the whole
   repository and the paths, deleted ones among them, only decide that it
   runs. A `:repository` linter's lines are compared unchanged with its
   run at the task's base, so it prints only what fails, without source
   positions or timings."
  [:map {:closed true}
   [:id :keyword]
   [:extensions [:vector {:min 1} [:string {:min 1}]]]
   [:command [:vector {:min 1} [:string {:min 1}]]]
   [:scope {:optional true} [:enum :changed-files :repository]]
   [:timeout-ms {:optional true} pos-int?]
   [:max-runs {:optional true} pos-int?]])

(defn ^{:stratum 0} repository-linter?
  "True when LINTER is declared `:scope :repository`."
  [linter]
  (= :repository (get linter :scope)))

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

(defn- ^{:stratum 0} lint->declaration
  "The declaration LINT makes, the config's lint keys once they have
   passed `Declaration`: declared when it names a linter, else absent,
   either way with its `:lint/required?`."
  [lint]
  (let [linters   (vec (get lint :lint/linters))
        status    (if (seq linters) :declared :absent)
        required? (true? (get lint :lint/required?))]
    {:status    status
     :linters   linters
     :required? required?}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Declaration
  "The config keys the :lint gate reads. Other keys are left alone."
  [:map
   [:lint/linters {:optional true} [:vector Linter]]
   [:lint/required? {:optional true} :boolean]])

(defn ^{:stratum 1} config-at-base
  "The CONFIG-KEYS of the config at BASE, checked against SCHEMA:
   `{:status :unlisted}` when git cannot list BASE, `{:status :absent}`
   when there is no file, `{:status :unreadable}` when the file is there
   but git cannot read it or it is not one EDN map
   (`config-file/parse-config`), `{:status :invalid :errors e}` when those
   keys fail SCHEMA, else `{:status :read :config m}`, M holding only the
   CONFIG-KEYS the file sets (nil for a blank or comment-only file).
   Listing first keeps a failed read from passing as no file."
  [ctx base config-keys schema]
  (let [listing (git-change/run ctx (git-change/git-argv "ls-tree" "--name-only" "--full-tree"
                                                         base "--" config-path))
        listed? (not (str/blank? listing))
        text    (when listed? (git-change/base-text ctx base config-path))
        data    (some->> text (config-file/parse-config config-path))
        config  (when (map? data) (select-keys data config-keys))
        errors  (when (some? config) (schema/explain schema config))]
    (cond
      (nil? listing)                           {:status :unlisted}
      (not listed?)                            {:status :absent}
      (or (nil? text) (anomaly/anomaly? data)) {:status :unreadable}
      errors                                   {:status :invalid :errors errors}
      :else                                    {:status :read :config config})))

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

(defn ^{:stratum 1} deleted-paths
  "Every path the checkout deleted against BASE, including the old path of
   each file it moved, sorted, or nil when git cannot list them. Rename
   detection would list a moved file only at its new path."
  [ctx base]
  (some->> (git-change/run ctx (git-change/git-argv "diff" "-z" "--name-only" "--no-renames"
                                                    "--diff-filter=D" base "--"))
           nul-separated
           sort
           vec))

(defn ^{:stratum 1} linter-paths
  "The PATHS whose extension LINTER declares."
  [linter paths]
  (let [extensions (set (get linter :extensions))]
    (filterv #(contains? extensions (extension %)) paths)))

(defn ^{:stratum 1} uncovered-paths
  "The PATHS whose extension no linter in LINTERS declares."
  [linters paths]
  (let [extensions (into #{} (mapcat :extensions) linters)]
    (filterv #(not (contains? extensions (extension %))) paths)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} declaration
  "What the config at BASE declares for the :lint gate: `config-at-base`'s
   status for a config it cannot use, `{:status :absent}` when there is no
   file, the file is blank or comment-only, or it declares no linters, else
   `{:status :declared :linters [...]}`. Absent and declared both carry
   `:required?`, the file's `:lint/required?` (false when unset)."
  [ctx base]
  (let [{:keys [status config] :as at-base} (config-at-base ctx base [:lint/linters :lint/required?]
                                                            Declaration)]
    (case status
      :read   (lint->declaration config)
      :absent {:status :absent :required? false}
      at-base)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (linter-paths {:extensions ["clj" "cljc"]} ["src/a.clj" "README.md" "b.cljc" ".clj"])
  (uncovered-paths [{:extensions ["clj"]}] ["src/a.clj" "README.md" "Makefile"])
  (declaration {:execution/worktree-path "."} "HEAD")
  :leave-this-here)
