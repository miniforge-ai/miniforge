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
(ns ai.miniforge.cli.main.commands.rule-source-fixtures
  "A real repository for `rule-source-test`: a base commit holding the
   rules and a PR commit that changes them or not. Git runs without the
   GIT_* variables a launching git hook may export, and every link points
   into the repository. `with-empty-repo` gives the other review tests a
   repo path that is a git worktree, which `pr-rules-refusal` requires,
   and `url-flow` stubs gh and the worktree for the URL flow."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.pr-review :as pr-review]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rule-mdc
  "An .mdc file that compiles to one rule."
  "---\ndewey: \"001\"\n---\nBody")

(def ^{:stratum 0} loosened
  "A rule file a PR puts in place of `rule-mdc`: still one rule."
  "---\ndewey: \"002\"\n---\nLoosened")

(def ^{:stratum 0} passed
  "A review result with no findings."
  {:pr-review/comments [] :pr-review/summary {:total 0 :auto-fixable 0 :needs-review 0
                                              :files-affected 0 :rules-violated 0}})

(defn ^{:stratum 0} git!
  "Run git `args` in `root`, with no GIT_* variable, a test identity and
   no hooks. Returns its trimmed output."
  [root & args]
  (let [env (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))]
    (str/trim (:out (apply process/shell {:dir root :env env :out :string :err :string}
                           "git" "-c" "user.name=test" "-c" "user.email=test@example.invalid"
                           "-c" "commit.gpgsign=false" "-c" "core.hooksPath=/dev/null" args)))))

(defn ^{:stratum 0} write!
  "Write `files`, a map of relative path to content, under `root`. A
   `[:link <target>]` content makes a link to `target`, relative, in place
   of the path, and a nil content deletes the path."
  [root files]
  (doseq [[rel content] files
          :let [path (fs/path root rel)]]
    (fs/create-dirs (fs/parent path))
    (fs/delete-if-exists path)
    (cond
      (nil? content)    nil
      (vector? content) (Files/createSymbolicLink path (fs/path (second content)) (make-array FileAttribute 0))
      :else             (spit (str path) content))))

(def ^{:stratum 0} ^:dynamic *repo*
  "The empty git repository `with-empty-repo` makes: a repo path for a
   review whose rules lie outside it, where `pr-rules-refusal` finds a
   worktree and nothing in it to check."
  nil)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-empty-repo
  "A `:once` fixture: bind `*repo*` to a new empty git repository while
   `f` runs, then delete it."
  [f]
  (let [dir (str (fs/create-temp-dir {:prefix "pr-review-repo-"}))]
    (try
      (git! dir "init" "-q")
      (binding [*repo* dir] (f))
      (finally (fs/delete-tree dir)))))

(defn ^{:stratum 1} url-flow
  "Stubs for the URL flow: PR 7 with base `base` and head `sha` from gh,
   reviewed in a worktree that stands in for `*repo*`, after `before`
   runs."
  [base sha & {:keys [before] :or {before (constantly nil)}}]
  {#'pr-lifecycle/parse-pr-url     (fn [_] {:number 7})
   #'pr/gh-pr-base-ref             (fn [_] base)
   #'pr/gh-pr-head-sha             (fn [_] sha)
   #'pr/working-dir                (constantly *repo*)
   #'pr-lifecycle/with-pr-worktree (fn [_ _ head f]
                                     (before)
                                     (dag/ok {:result (f {:worktree-path *repo*}) :sha head}))})

(def ^{:stratum 1} base-files
  "The base commit's files: two rule directories, a pack and a source file."
  {"rules/a.mdc" rule-mdc "other/b.mdc" rule-mdc
   "packs/p.edn" (pr-str {:pack/rules []}) "src/a.clj" "(ns a)\n"})

(defn ^{:stratum 1} commit!
  "Write `files` under `root` and commit them all. Returns the commit."
  [root files]
  (write! root files)
  (git! root "add" "-A")
  (git! root "commit" "-q" "--allow-empty" "-m" "change")
  (git! root "rev-parse" "HEAD"))

(defn ^{:stratum 1} review
  "Run `run-pr-review!` on the repo at `root`, or on its subdirectory
   `from`, against `base`, with `rules`, a map of :standards or :pack to a
   path under `root`, and the scan counted, not run. Returns
   `{:output :scans}`."
  [root base rules & {:keys [from]}]
  (let [scans  (atom 0)
        output (with-redefs [scanner/pr-review (fn [& _] (swap! scans inc) passed)]
                 (with-out-str
                   (binding [*err* *out*]
                     (pr-review/run-pr-review!
                      (cond-> root from (str "/" from)) (merge {:base-ref base} (update-vals rules #(str root "/" %)))))))]
    {:output output :scans @scans}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-pr
  "Call `f` with the repo root and its base commit: the base holds
   `base-files` and `base-extra`, and HEAD is the PR's commit of
   `pr-files`. The repo is deleted afterwards."
  [base-extra pr-files f]
  (let [root (str (fs/create-temp-dir {:prefix "rule-source-test-"}))]
    (try
      (git! root "init" "-q")
      (let [base (commit! root (merge base-files base-extra))]
        (commit! root pr-files)
        (f root base))
      (finally (fs/delete-tree root)))))
