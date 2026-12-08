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
(ns ai.miniforge.agent.file-artifacts
  "Fallback artifact collection from files written in the working tree."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.set :as set]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Porcelain parsing and artifact shaping
(def ^{:stratum 0} ^:private artifact-manifest-name
  "Optional metadata manifest written by the agent."
  "miniforge-artifact.edn")

(def ^{:stratum 0} ^:private failed-exit-code
  "Default process exit code for missing executor status."
  1)

(def ^{:stratum 0} ^:private empty-changed-paths
  {:create #{} :modify #{} :delete #{}})

(defn ^{:stratum 0} shell-quote
  "Quote a value for a POSIX shell command string.

   Public so sibling namespaces that build executor command strings
   (e.g. artifact-session's capsule reads) quote paths the same way."
  [value]
  (str "'" (str/replace (str value) #"'" "'\"'\"'") "'"))

(defn- ^{:stratum 0} valid-base-ref?
  "True when `base-ref` can be used as a git diff base candidate."
  [base-ref]
  (and (string? base-ref) (not (str/blank? base-ref))))

(defn- ^{:stratum 0} normalize-base-refs
  [base-refs]
  (if (sequential? base-refs)
    base-refs
    [base-refs]))

(defn- ^{:stratum 0} tracked-addition?
  "Return true when the porcelain status indicates a newly added tracked file."
  [status]
  (or (= \A (nth status 0))
      (= \A (nth status 1))))

(defn- ^{:stratum 0} deleted?
  "Return true when the porcelain status indicates deletion."
  [status]
  (or (= \D (nth status 0))
      (= \D (nth status 1))))

(defn- ^{:stratum 0} name-status-entries
  "Parse one `git diff --name-status` line into action/path entries."
  [line]
  (let [[status old-path new-path] (str/split line #"\t")
        code (some-> status first)]
    (case code
      \A [{:action :create :path old-path}]
      \D [{:action :delete :path old-path}]
      \R [{:action :delete :path old-path}
          {:action :create :path new-path}]
      \C [{:action :create :path new-path}]
      \M [{:action :modify :path old-path}]
      \T [{:action :modify :path old-path}]
      [])))

(defn ^{:stratum 0} empty-snapshot
  "Return an empty working tree snapshot."
  []
  {:untracked #{}
   :modified #{}
   :deleted #{}
   :added #{}})

(defn- ^{:stratum 0} add-entry
  "Add a parsed porcelain entry into the snapshot."
  [snapshot {:keys [bucket path]}]
  (update snapshot bucket conj path))

(defn- ^{:stratum 0} file-entry
  "Build a synthetic artifact entry for a written file."
  [working-dir action path]
  {:path path
   :content (if (= :delete action) "" (slurp (io/file working-dir path)))
   :action action})

(defn- ^{:stratum 0} add-diff-entry
  "Add a parsed name-status entry into changed path sets."
  [changed {:keys [action path]}]
  (if (and action path)
    (update changed action conj path)
    changed))

(defn- ^{:stratum 0} merge-changed
  "Union changed path maps."
  [& changeds]
  (apply merge-with set/union changeds))

(defn- ^{:stratum 0} path-action
  "The one action for `path`, which both `diff` (the task base against the
   working tree) and `dirty` (HEAD against the working tree) report. The
   base decides create: a path the diff adds was not in the base, whatever
   a later round did to it. The working tree decides delete: a path the
   snapshot deletes is gone. Any other path was in the base and is still
   there."
  [diff dirty path]
  (cond
    (contains? (:create diff) path) :create
    (contains? (:delete dirty) path) :delete
    :else :modify))

(defn- ^{:stratum 0} has-changed-paths?
  "True when a diff changed-path map contains at least one path."
  [changed]
  (boolean (some seq (vals changed))))

(defn- ^{:stratum 0} safe-resolve
  "Resolve `path` under `working-dir` defensively. Returns a regular-file
   `java.io.File` when:
   - `path` is non-blank
   - the canonical target stays inside `working-dir` (rejects absolute
     paths, `..` escapes, and symlinks pointing outside)
   - the target exists and is a regular file (not a directory)
   Returns nil otherwise. Paths come from agent-produced artifacts, so
   this is a real boundary check, not paranoia."
  [working-dir path]
  (try
    (when (and (string? path) (not (str/blank? path)))
      (let [base   (.getCanonicalFile (io/file working-dir))
            target (.getCanonicalFile (io/file working-dir path))]
        (when (and (.exists target)
                   (.isFile target)
                   (.startsWith (.toPath target) (.toPath base)))
          target)))
    (catch java.io.IOException _ nil)
    (catch SecurityException _ nil)
    (catch IllegalArgumentException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} successful-exec?
  "True when executor result reports success and a zero exit code."
  [result]
  (let [exit-code (get-in result [:data :exit-code] failed-exit-code)]
    (and (:ok? result)
         (zero? exit-code))))

(defn- ^{:stratum 1} modified?
  "Return true when the porcelain status indicates a tracked file change."
  [status]
  (or (= \M (nth status 0))
      (= \M (nth status 1))
      (= \R (nth status 0))
      (= \R (nth status 1))
      (= \C (nth status 0))
      (= \C (nth status 1))
      (= \T (nth status 0))
      (= \T (nth status 1))
      (tracked-addition? status)))

(defn- ^{:stratum 1} manifest-path
  "Return the manifest file path for a working dir."
  [working-dir]
  (str (io/file working-dir artifact-manifest-name)))

(defn- ^{:stratum 1} changed-paths
  "Compute created/modified/deleted paths attributable to the current session."
  [pre post]
  (let [dirty-before (apply set/union (map #(get pre % #{})
                                           [:untracked :modified :added]))
        created (set/union
                 (set/difference (get post :untracked #{}) (get pre :untracked #{}))
                 (set/difference (get post :added #{}) (get pre :added #{})))
        modified (-> (set/difference (get post :modified #{}) (get pre :modified #{}))
                     (set/difference dirty-before)
                     (set/difference created))
        deleted (-> (set/difference (get post :deleted #{}) (get pre :deleted #{}))
                    (set/difference dirty-before))]
    {:create (disj created artifact-manifest-name)
     :modify (disj modified artifact-manifest-name)
     :delete (disj deleted artifact-manifest-name)}))

(defn- ^{:stratum 1} snapshot->changed-paths
  "Convert a current dirty snapshot into changed path sets."
  [snapshot]
  {:create (disj (set/union (:untracked snapshot #{})
                            (:added snapshot #{}))
                 artifact-manifest-name)
   :modify (disj (:modified snapshot #{}) artifact-manifest-name)
   :delete (disj (:deleted snapshot #{}) artifact-manifest-name)})

(defn- ^{:stratum 1} merge-task-changes
  "The task's changed paths, each under one action: `diff` (the task base
   against the working tree) and `dirty` (the current snapshot's changed
   paths). A path both report goes where `path-action` puts it, so a file
   created in an earlier round and edited since is one create, not a
   create and a modify."
  [diff dirty]
  (let [in-both (set/intersection (apply set/union (vals diff))
                                  (apply set/union (vals dirty)))
        without-both (fn [changed]
                       (update-vals changed #(set/difference % in-both)))]
    (reduce (fn [changed path]
              (update changed (path-action diff dirty path) conj path))
            (merge-changed (without-both diff) (without-both dirty))
            in-both)))

(defn- ^{:stratum 1} diff-against-ref
  "Return changed paths between `base-ref` and the current working tree."
  [working-dir base-ref]
  (when (and working-dir (valid-base-ref? base-ref))
    (let [{:keys [exit out]} (shell/sh "git" "-C" working-dir
                                       "diff" "--name-status" base-ref "--")]
      (when (zero? exit)
        (reduce add-diff-entry
                empty-changed-paths
                (mapcat name-status-entries (str/split-lines out)))))))

(defn- ^{:stratum 1} read-rehydrated-file
  "Read one rehydration entry. Returns the file map or nil for any
   failure (path traversal, missing/non-regular file, permissions,
   read errors). Skipping unreadable paths is preferable to bubbling
   an exception that fails the entire review phase."
  [working-dir path action]
  (if (= :delete action)
    {:path path :content "" :action :delete}
    (when-let [file (safe-resolve working-dir path)]
      (try
        {:path path :content (slurp file) :action action}
        (catch java.io.IOException _ nil)
        (catch SecurityException _ nil)))))

(defn- ^{:stratum 1} read-file-via-executor
  "Read a file's content from the capsule. Returns empty string on failure."
  [exec! executor env-id working-dir path]
  (let [r (exec! executor env-id (str "cat " (shell-quote path)) {:workdir working-dir})]
    (get-in r [:data :stdout] "")))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} porcelain-entry
  "Parse a single git status --porcelain=v1 line."
  [line]
  (when (>= (count line) 3)
    (let [status (subs line 0 2)
          raw-path (subs line 3)
          path (if (str/includes? raw-path " -> ")
                 (second (str/split raw-path #" -> " 2))
                 raw-path)]
      (cond
        (= status "??") {:bucket :untracked :path path}
        (deleted? status) {:bucket :deleted :path path}
        (tracked-addition? status) {:bucket :added :path path}
        (modified? status) {:bucket :modified :path path}
        :else nil))))

(defn- ^{:stratum 2} read-manifest
  "Read optional artifact metadata from the working directory."
  [working-dir]
  (let [path (manifest-path working-dir)
        file (io/file path)]
    (when (.exists file)
      (-> (slurp file)
          edn/read-string
          (select-keys [:code/summary :code/tests-needed?])))))

(defn- ^{:stratum 2} first-diff-against-ref
  "Try base refs in order and return the first non-empty successful diff."
  [working-dir base-refs]
  (loop [[base-ref & remaining] (filter valid-base-ref? base-refs)
         empty-diff nil]
    (if base-ref
      (if-let [changed (diff-against-ref working-dir base-ref)]
        (if (has-changed-paths? changed)
          changed
          (recur remaining changed))
        (recur remaining empty-diff))
      empty-diff)))

(defn- ^{:stratum 2} rehydration-entry
  "Build one `:code/files` entry for `path` under `working-dir`,
   honoring the action recorded in `action-by-path` (defaulting to
   `:modify`). Named so callers can pass it via `partial` instead of
   hoisting the closure into an inline `fn`."
  [working-dir action-by-path path]
  (read-rehydrated-file working-dir
                        path
                        (get action-by-path path :modify)))

(defn- ^{:stratum 2} read-manifest-via-executor
  "Read the artifact manifest from the capsule, if present."
  [exec! executor env-id working-dir]
  (let [r (exec! executor env-id
                 (str "cat " (shell-quote artifact-manifest-name))
                 {:workdir working-dir})]
    (when (successful-exec? r)
      (try (-> (get-in r [:data :stdout])
               edn/read-string
               (select-keys [:code/summary :code/tests-needed?]))
           (catch Exception _ nil)))))

(defn- ^{:stratum 2} changed-path->file-entry
  "Build a file entry map for a changed path, reading content via executor."
  [exec! executor env-id working-dir action path]
  {:path path
   :content (if (= :delete action)
              ""
              (read-file-via-executor exec! executor env-id working-dir path))
   :action action})

(defn- ^{:stratum 2} diff-against-ref-via-executor
  "Return changed paths between `base-ref` and the capsule working tree."
  [exec! executor env-id working-dir base-ref]
  (when (valid-base-ref? base-ref)
    (let [result (exec! executor env-id
                        (str "git diff --name-status "
                             (shell-quote base-ref)
                             " --")
                        {:workdir working-dir})]
      (when (successful-exec? result)
        (reduce add-diff-entry
                empty-changed-paths
                (mapcat name-status-entries
                        (str/split-lines (get-in result [:data :stdout] ""))))))))

;------------------------------------------------------------------------------ Layer 3

(defn- ^{:stratum 3} worktree-changed-paths
  "Merge committed task diff and current dirty snapshot paths."
  [working-dir base-refs snapshot]
  (merge-task-changes
   (or (first-diff-against-ref working-dir (normalize-base-refs base-refs))
       empty-changed-paths)
   (snapshot->changed-paths snapshot)))

(defn- ^{:stratum 3} synthetic-artifact
  "Build a synthetic code artifact from written file sets."
  [working-dir changed]
  (let [files (->> [[:create (:create changed)]
                    [:modify (:modify changed)]
                    [:delete (:delete changed)]]
                   (mapcat (fn [[action paths]]
                             (map #(file-entry working-dir action %) (sort paths))))
                   vec)]
    (when (seq files)
      (merge {:code/files files
              :code/summary (str (count files)
                                 " files collected from agent working directory (no MCP submit)")
              :code/language "clojure"
              :code/tests-needed? true}
             (read-manifest working-dir)))))

;; Working tree snapshot and fallback artifact collection
(defn ^{:stratum 3} snapshot-working-dir
  "Capture the current git dirty state for a working directory.

   Returns sets of paths relative to working-dir. Paths already staged
   as new files are tracked in :added so they can still be treated as
   :create during fallback artifact synthesis.

   Returns:
   - a snapshot map `{:untracked :modified :deleted :added}` on
     success
   - a `:fault` anomaly when `git status` returns a non-zero exit
     code (carrying `:working-dir`, `:exit`, `:stderr`)

   This is the canonical, anomaly-returning entry point. The single
   internal caller (`collect-written-files`) branches on
   `anomaly/anomaly?` and falls through to `nil` so a missing or
   broken git repo never aborts the surrounding review phase."
  [working-dir]
  (let [{:keys [exit out err]} (shell/sh "git" "-C" working-dir
                                         "status" "--porcelain=v1"
                                         "--untracked-files=all"
                                         "--ignored=no" "--" ".")]
    (if (zero? exit)
      (reduce add-entry
              (empty-snapshot)
              (keep porcelain-entry (str/split-lines out)))
      (anomaly/anomaly :fault
                       "Failed to snapshot working directory"
                       {:working-dir working-dir
                        :exit exit
                        :stderr err}))))

(defn ^{:stratum 3} snapshot-via-executor
  "Capture git dirty state inside a capsule via the executor.

   Like snapshot-working-dir but runs git status through the executor
   instead of shelling out locally."
  [exec! executor env-id working-dir]
  (let [result (exec! executor env-id
                      "git status --porcelain=v1 --untracked-files=all --ignored=no -- ."
                      {:workdir working-dir})]
    (if (successful-exec? result)
      (reduce add-entry
              (empty-snapshot)
              (keep porcelain-entry (str/split-lines (get-in result [:data :stdout] ""))))
      (empty-snapshot))))

(defn ^{:stratum 3} rehydrate-files
  "Read file content from `working-dir` for each path in `paths`,
   producing the `:code/files` vector callers expect.

   Used when an upstream phase persisted only paths-as-metadata
   (`:code/file-paths` / `:code/file-actions` from
   `lightweight-curated-artifact`) and a downstream phase needs the
   content reconstituted. After the implement phase boundary persists
   dirty work as a commit on the task branch, the worktree is clean
   at HEAD — `git status --porcelain` returns empty and the existing
   `collect-written-files` fallback yields no content. This function
   reads the still-on-disk content directly so the reviewer (and any
   later phase) can see what landed.

   `paths` is the sequence of file paths to read (relative to
   `working-dir`). `actions` is the parallel sequence of action
   keywords (`:create` / `:modify` / `:delete`); when omitted, every
   present path is treated as `:modify`. For `:delete` actions the
   content is the empty string.

   Paths that fail validation (absolute, `..` escape, symlink-out,
   directory at path), do not exist, or are unreadable for any reason
   are skipped — better to under-report than to invent content or
   fail a downstream phase on a stray path produced by an agent.

   Returns a vector of `{:path :content :action}` maps, possibly
   empty. Returns nil when `working-dir` is nil."
  ([working-dir paths]
   (rehydrate-files working-dir paths nil))
  ([working-dir paths actions]
   (when working-dir
     (let [action-by-path (zipmap paths (or actions (repeat :modify)))]
       (->> paths
            (keep (partial rehydration-entry working-dir action-by-path))
            vec)))))

(defn- ^{:stratum 3} changed-paths->file-entries
  "Convert changed-paths result to a flat vector of file entry maps."
  [changed exec! executor env-id working-dir]
  (->> [[:create (:create changed)]
        [:modify (:modify changed)]
        [:delete (:delete changed)]]
       (mapcat (fn [[action paths]]
                 (map #(changed-path->file-entry exec! executor env-id working-dir action %)
                      (sort paths))))
       vec))

(defn- ^{:stratum 3} first-diff-against-ref-via-executor
  "Try base refs in order inside the capsule."
  [exec! executor env-id working-dir base-refs]
  (loop [[base-ref & remaining] (filter valid-base-ref? base-refs)
         empty-diff nil]
    (if base-ref
      (if-let [changed (diff-against-ref-via-executor
                        exec! executor env-id working-dir base-ref)]
        (if (has-changed-paths? changed)
          changed
          (recur remaining changed))
        (recur remaining empty-diff))
      empty-diff)))

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} collect-written-files
  "Collect files written during the agent session into a synthetic code artifact.

   Uses the pre-session snapshot to exclude files that were already dirty before
   the session started.

   `snapshot-working-dir` is anomaly-returning; we treat any anomaly
   the same way we treat a thrown exception — return nil so a broken
   working tree never aborts the review phase. The `try/catch` covers
   non-anomaly throws from downstream IO (e.g. `synthetic-artifact`
   reading file content)."
  [pre-snapshot working-dir]
  (when pre-snapshot
    (try
      (let [snap (snapshot-working-dir working-dir)]
        (when-not (anomaly/anomaly? snap)
          (->> snap
               (changed-paths pre-snapshot)
               (synthetic-artifact working-dir))))
      (catch Exception _
        nil))))

(defn ^{:stratum 4} collect-worktree-files
  "Collect the promoted worktree artifact.

   Unlike `collect-written-files`, this is not limited to the current
   LLM session. It compares the current worktree against the task base
   ref when one is known, then merges in untracked dirty files. This is
   the environment-promotion path: previously committed repair work is
   still part of the artifact even when the current session only touched
   one follow-up file or wrote nothing new."
  ([working-dir]
   (collect-worktree-files working-dir nil))
  ([working-dir base-refs]
   (when working-dir
     (try
       (let [snap (snapshot-working-dir working-dir)]
         (when-not (anomaly/anomaly? snap)
           (synthetic-artifact working-dir
                               (worktree-changed-paths working-dir
                                                       base-refs
                                                       snap))))
       (catch Exception _
         nil)))))

(defn- ^{:stratum 4} worktree-changed-paths-via-executor
  "Merge committed task diff and current dirty snapshot paths in a capsule."
  [exec! executor env-id working-dir base-refs snapshot]
  (merge-task-changes
   (or (first-diff-against-ref-via-executor
        exec! executor env-id working-dir (normalize-base-refs base-refs))
       empty-changed-paths)
   (snapshot->changed-paths snapshot)))

(defn- ^{:stratum 4} worktree-artifact-via-executor
  [exec! executor env-id working-dir changed]
  (let [files (changed-paths->file-entries changed exec! executor env-id working-dir)]
    (when (seq files)
      (merge {:code/files files
              :code/summary (str (count files)
                                 " files collected from capsule working directory (no MCP submit)")
              :code/tests-needed? true}
             (read-manifest-via-executor exec! executor env-id working-dir)))))

(defn ^{:stratum 4} collect-written-files-via-executor
  "Like collect-written-files but runs git status inside a capsule via executor.
   Reads file contents from the capsule for the synthetic artifact."
  [pre-snapshot exec! executor env-id working-dir]
  (when pre-snapshot
    (try
      (let [changed (changed-paths pre-snapshot
                                   (snapshot-via-executor exec! executor env-id working-dir))
            files (changed-paths->file-entries changed exec! executor env-id working-dir)]
        (when (seq files)
          (merge {:code/files files
                  :code/summary (str (count files)
                                     " files collected from capsule working directory (no MCP submit)")
                  :code/tests-needed? true}
                 (read-manifest-via-executor exec! executor env-id working-dir))))
      (catch Exception _
        nil))))

;------------------------------------------------------------------------------ Layer 5

(defn ^{:stratum 5} collect-worktree-files-via-executor
  "Like collect-worktree-files but reads git state and content in a capsule."
  ([exec! executor env-id working-dir]
   (collect-worktree-files-via-executor exec! executor env-id working-dir nil))
  ([exec! executor env-id working-dir base-refs]
   (when working-dir
     (try
       (let [snap (snapshot-via-executor exec! executor env-id working-dir)
             changed (worktree-changed-paths-via-executor
                      exec! executor env-id working-dir base-refs snap)]
         (worktree-artifact-via-executor exec! executor env-id working-dir changed))
       (catch Exception _
         nil)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (snapshot-working-dir (System/getProperty "user.dir"))

  (collect-written-files (snapshot-working-dir (System/getProperty "user.dir"))
                         (System/getProperty "user.dir"))

  :leave-this-here)
