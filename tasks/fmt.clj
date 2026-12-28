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
(ns fmt
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.string :as str]
   [fmt-wrap]
   [lint]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} staged-files
  "Staged paths that are added, copied, modified or renamed: a rename is
   listed by its new path, which may carry edits too. Throws when git
   fails, so a failed listing fails the task instead of listing nothing."
  []
  (-> (p/shell {:out :string} "git" "diff" "--cached" "--name-only" "--diff-filter=ACMR")
      :out
      str/split-lines
      (->> (remove str/blank?))))

(defn ^{:stratum 0} tracked-files
  "Every tracked path, listed NUL-separated: a line-separated listing
   quotes a path with non-ASCII characters, and no file pattern matches
   the quoted form. Throws when git fails, as `staged-files` does."
  []
  (-> (p/shell {:out :string} "git" "ls-files" "-z")
      :out
      (str/split #"\u0000")
      (->> (remove str/blank?))))

(defn ^{:stratum 0} copy-index
  "Copy the staged content of PATHS in the repository at REPO into DIR,
   under the same relative paths, and return the copies' paths. Neither
   the index nor the working tree changes."
  [repo dir paths]
  (when (seq paths)
    (p/shell {:in (str/join "\u0000" paths)}
             "git" "-C" repo "checkout-index" (str "--prefix=" (fs/unixify dir) "/") "-z" "--stdin"))
  (mapv #(str (fs/path dir %)) paths))

(def ^{:stratum 0} cljfmt-command
  "cljfmt's CLI, with the release pinned in tasks/fmt/cljfmt.edn read in
   place of the workspace's bb.edn. `--deps-root /` gives every checkout
   one cache entry, as `stratum.policy/tool-root` does for stratum-lint,
   so a cljfmt resolved once starts without Java in a fresh worktree."
  ["bb" "--config" "tasks/fmt/cljfmt.edn" "--deps-root" "/" "-m" "cljfmt.main"])

(def ^{:stratum 0} cljfmt-file-pattern
  "cljfmt's default --file-pattern: Clojure, ClojureScript, .cljc, .cljx
   and Babashka sources."
  #"\.(?:clj[csx]?|bb)$")

(def ^{:stratum 0} vendored-dir
  "clj-kondo configs that libraries ship, copied in by clj-kondo. They stay
   as each library wrote them."
  ".clj-kondo/imports/")

(def ^{:stratum 0} batch-files
  "Most paths one cljfmt or git run is given. 200 repository paths stay
   well under Windows' 32,767-character command line."
  200)

(defn ^{:stratum 0} run-batched
  "Run COMMAND over PATHS, at most SIZE paths a run, and return the
   highest exit: 0 when every run exits 0, as when there are no PATHS."
  [command size paths]
  (->> (partition-all size paths)
       (mapv #(:exit (apply p/shell {:continue true} (concat command %))))
       (reduce max 0)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} staged-by-ext [ext]
  (->> (staged-files)
       (filter (fn [f] (str/ends-with? f ext)))))

(defn ^{:stratum 1} clj-sources
  "The PATHS cljfmt formats: those `cljfmt-file-pattern` matches, outside
   `vendored-dir`."
  [paths]
  (->> paths
       (filter #(re-find cljfmt-file-pattern %))
       (remove #(str/starts-with? % vendored-dir))))

(defn ^{:stratum 1} cljfmt
  "Run cljfmt's MODE, :check or :fix, over PATHS, reading .cljfmt.edn at
   the repository root, and return the highest exit. :check exits 1 when a
   file is not formatted, after printing the change :fix would make."
  [mode paths]
  (run-batched (conj cljfmt-command (name mode) "--parallel") batch-files paths))

(defn ^{:stratum 1} restage
  "Stage PATHS again. Each is a path, not a pattern: without
   --literal-pathspecs, git reads `a[1].clj` as a glob that also matches
   `a1.clj`, and would stage that file's unstaged changes too."
  [paths]
  (run-batched ["git" "--literal-pathspecs" "add" "--"] batch-files paths))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} clj-staged
  "Format the staged Clojure files with cljfmt and re-stage them. Returns
   nil, or the exit to fail the commit with. A file with unstaged changes
   is not fixed: fixing rewrites the working-tree file, and staging that
   would commit the changes left out of the commit. `lint/stratum-staged`
   leaves such a file unfixed too. Its staged content is checked instead,
   from a copy of the index."
  []
  (let [dirty                     (lint/unstaged-files)
        files                     (clj-sources (staged-files))
        {partly true whole false} (group-by (comp boolean dirty) files)]
    (println (msg/t :fmt/clj-staged {:count (count files)}))
    (when (seq partly)
      (println (msg/t :severity/warning) (msg/t :fmt/partially-staged-check-only)
               (str/join (msg/t :list/separator) partly)))
    (let [exit (max (cljfmt :fix whole)
                    (restage whole)
                    (fs/with-temp-dir [dir {:prefix "fmt-staged-"}]
                      (cljfmt :check (copy-index "." dir partly))))]
      (when (pos? exit)
        (println (msg/t :severity/error) (msg/t :fmt/clj-staged-failed {:exit exit}))
        exit))))

(defn ^{:stratum 2} clj-all
  "Run cljfmt's MODE (see `cljfmt`) over every tracked Clojure file.
   Returns nil, or the exit to fail with."
  [mode]
  (let [exit (cljfmt mode (clj-sources (tracked-files)))]
    (when (pos? exit)
      (println (msg/t :severity/error) (msg/t :fmt/clj-all-failed {:exit exit}))
      exit)))

(defn ^{:stratum 2} md-staged []
  (let [md-files (->> (staged-by-ext ".md")
                      ;; Markdown under test-resources/ or fixtures/ is DATA —
                      ;; verbatim copies of a generator's output that tests
                      ;; parse. Wrapping it breaks the verbatim property and
                      ;; can split a frontmatter value across lines, corrupting
                      ;; what the fixture exists to pin. Prose formatting is
                      ;; for prose.
                      (remove #(re-find #"(?i)(^|/)(test-resources|fixtures?)/" %)))]
    (if (seq md-files)
      (do
        (println "📝 Formatting" (count md-files) "Markdown file(s)...")
        ;; Wrap long prose lines before linting
        (doseq [f md-files]
          (when (fmt-wrap/wrap-md-file! f)
            (println "  ↳ wrapped long lines in" f)))
        (let [{:keys [exit]} (apply p/sh "markdownlint" "--fix" md-files)]
          (when-not (zero? exit)
            (System/exit exit)))
        ;; Re-add the fixed files to staging
        (restage md-files))
      (println "✓ No Markdown files to format"))))
