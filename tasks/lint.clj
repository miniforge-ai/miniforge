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
(ns lint
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.string :as str]
   [commit-budget]
   [stratum]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} staged-files []
  (-> (p/sh "git" "diff" "--cached" "--name-only" "--diff-filter=ACM")
      :out
      str/split-lines
      (->> (remove str/blank?))))

(defn ^{:stratum 0} unstaged-files
  "Files with working-tree changes beyond what's staged — a partially
   staged file (e.g. after `git add -p`) shows up here too. Throws when
   git fails: an empty listing would pass every partially staged file
   off as fully staged, and fixing and re-staging one commits its
   unstaged changes."
  []
  (-> (p/shell {:out :string} "git" "diff" "--name-only")
      :out
      str/split-lines
      (->> (remove str/blank?))
      set))

(defn ^{:stratum 0} clj-all []
  (println "🔍 Linting all Clojure files...")
  (println "Directories: bases components development/src")
  (let [{:keys [exit out err]} (p/sh {:out :string :err :string}
                                     "clj-kondo" "--lint" "bases" "components" "development/src")]
    (when-not (str/blank? out) (println out))
    (when-not (str/blank? err) (binding [*out* *err*] (println err)))
    ;; Same policy as clj-staged: warnings (exit 2) pass, errors and
    ;; unexpected exits fail. Moot while CI's tee pipe masked this exit;
    ;; pipefail made it live, and repo-wide warnings must not gate CI.
    (when-not (contains? #{0 2} exit)
      (println "❌ Linting failed with exit code:" exit)
      (System/exit exit))))

(def ^{:stratum 0} kondo-cache-globs
  "The workspace's source trees, read into the cache `kondo-files` checks
   a linted file's calls against."
  ["components/*/src" "bases/*/src" "projects/*/src" "development/src" "tasks"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} kondo-cache-dirs
  "The directories `kondo-cache-globs` matches under the current one."
  []
  (->> kondo-cache-globs
       (mapcat #(fs/glob "." %))
       (filter fs/directory?)
       (map str)
       sort))

(defn ^{:stratum 1} staged-by-ext [ext]
  (->> (staged-files)
       (filter (fn [f] (str/ends-with? f ext)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} kondo-files
  "clj-kondo over FILES, failing on errors only, against a cache built
   fresh from the workspace's sources and deleted after: the :lint gate's
   command in .miniforge/config.edn. A kept cache holds the arities an
   earlier run saw, so it denies a correct call into a namespace changed
   since; no cache misses a wrong-arity call into a namespace FILES leave
   alone. Returns clj-kondo's exit."
  [files]
  (if (empty? files)
    0
    (let [cache (str (fs/create-temp-dir {:prefix "kondo-cache-"}))]
      (try
        (apply p/shell "clj-kondo" "--parallel" "--dependencies" "--cache-dir" cache
               "--lint" (kondo-cache-dirs))
        (:exit (apply p/shell {:continue true} "clj-kondo" "--cache-dir" cache
                      "--fail-level" "error" "--lint" files))
        (finally (fs/delete-tree cache))))))

(defn ^{:stratum 2} clj-staged []
  (let [clj-files (->> (concat (staged-by-ext ".clj")
                               (staged-by-ext ".cljs")
                               (staged-by-ext ".cljc")
                               (staged-by-ext ".edn"))
                       ;; Exclude .clj-kondo imports (library configs)
                       (remove (fn [f] (str/starts-with? f ".clj-kondo/")))
                       ;; Exclude generated pack EDN (machine-generated, not parseable by kondo)
                       (remove (fn [f] (str/ends-with? f ".pack.edn"))))]
    (if (seq clj-files)
      (let [_ (println "🔍 Linting" (count clj-files) "Clojure file(s)...")
            _ (println "Files:" (str/join ", " clj-files))
            {:keys [exit out err]} (apply p/sh {:out :string :err :string}
                                          "clj-kondo" "--cache" "true" "--lint" clj-files)]
        (when-not (str/blank? out) (println out))
        (when-not (str/blank? err) (binding [*out* *err*] (println err)))
        ;; Exit 0 = success, 2 = warnings only, 3 = errors
        ;; Allow warnings but fail on errors
        (when (= exit 3)
          (println "❌ Linting failed with errors (exit code 3)")
          (System/exit 3)))
      (println "✓ No Clojure files to lint"))))

(defn ^{:stratum 2} stratum-staged
  "Autofix, the same shape `bb fmt:md` already uses (fmt/md-staged runs
   markdownlint --fix and re-stages): stratum-lint infers each def's real
   stratum from the same-file reference graph and regroups under
   regenerated headings, so a decorative/misordered heading never reaches
   a commit. Every staged file is fixed, with Layer headings or without:
   --fix infers strata from the reference graph, not from headings, so a
   file with none gains them, and the post-fix check then holds it to the
   layer budget like any other.

   A file with unstaged changes beyond what's staged (e.g. after `git add
   -p`) is lint-checked instead of autofixed — --fix operates on the
   working-tree file, and re-staging it whole would silently include
   work-in-progress the developer deliberately left unstaged. Mechanics
   live in the `stratum` namespace (rule 210: this dispatcher plus that
   namespace's own chain would be 4 real layers in one file).

   Mid-merge, returns before touching the index at all — the same
   exemption `bb commit-budget` applies, via the same
   `commit-budget/merge-in-progress?`. A merge commit's staged set
   includes every file arriving from the merged-in branch, which the
   merging author did not touch and which was already gated on the PR
   that introduced it; a file legitimately mid-way through its own
   namespace-split wave on main (SL003 there by design) must not block
   an unrelated merge. Skipping before the file listing keeps the skip
   total: no incoming file is read, autofixed, or re-staged."
  []
  (if (commit-budget/merge-in-progress?)
    (println "🔍 stratum-lint: skipped (merge in progress) — incoming files were gated on their own PRs.")
    (let [files (->> (concat (staged-by-ext ".clj")
                             (staged-by-ext ".cljc"))
                     (remove (fn [f] (str/starts-with? f ".clj-kondo/"))))]
      (if (seq files)
        (let [dirty (unstaged-files)
              unsafe (filter dirty files)
              safe (remove dirty files)]
          (println "🔍 Stratum-linting" (count files) "Clojure file(s)...")
          (when (seq unsafe) (stratum/lint-only-and-fail! unsafe))
          (when (seq safe) (stratum/autofix-and-restage! safe)))
        (println "✓ No Clojure files to stratum-lint")))))
