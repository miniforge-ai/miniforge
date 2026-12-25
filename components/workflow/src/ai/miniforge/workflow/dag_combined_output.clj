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
(ns ai.miniforge.workflow.dag-combined-output
  "What a finished DAG built, as one change to the run's checkout.

   `combine!` merges the branches of the plan's leaf tasks (completed tasks
   no other task depends on; each one's branch already holds its
   dependencies' work) into one commit, with the merge a task with several
   dependencies gets (`dag-merge`). `land!` applies that commit's changes
   to the run's checkout, all or nothing, so the phases after the DAG check
   what the tasks built together."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} combined-task-id
  "The task id the leaves' merge runs under. It names the merge's ref, so
   it is a plain string."
  "dag-combined-output")

(def ^{:stratum 0} no-resolution-budget
  "A conflict-resolution budget of no iterations: the loop ends before any
   edit, so a conflict, with conflict markers or without (a file one leaf
   changes and another deletes), is neither resolved nor committed."
  {:max-iterations 0})

(defn ^{:stratum 0} leaf-task-ids
  "TASKS-MAP's tasks in COMPLETED-IDS that no task in it depends on, in a
   stable order."
  [tasks-map completed-ids]
  (let [depended-on (into #{} (mapcat :task/deps) (vals tasks-map))]
    (->> completed-ids
         (filter #(contains? tasks-map %))
         (remove depended-on)
         (sort-by str)
         vec)))

(defn ^{:stratum 0} git-failure
  "The anomaly for a git step of `land!` that exited non-zero."
  [type message-key params result]
  (anomaly/anomaly type
                   (messages/t message-key (assoc params :error (str/trim (str (:err result)))))
                   {:git/exit (:exit result) :git/stderr (:err result)}))

(defn ^{:stratum 0} raw-entries
  "The entries `git diff --raw --no-renames` printed in OUT, each as
   `{:path :modes}` with the entry's mode before and after."
  [out]
  (into []
        (keep (fn [line]
                (when-let [[_ before after path] (re-matches #":(\d{6}) (\d{6}) [^\t]*\t(.*)" line)]
                  {:path path :modes (hash-set before after)})))
        (str/split-lines (str out))))

(def ^{:stratum 0} config-proof-diff-args
  "Arguments every `land!` diff passes, so that repository or user config
   cannot change what it reports. `--no-textconv` keeps a configured text
   conversion out of the patch, which must carry the committed bytes;
   `--ignore-submodules=none` keeps `diff.ignoreSubmodules` and
   `submodule.<name>.ignore` from hiding a submodule's revision change
   from `submodule-change`."
  ["--no-textconv" "--ignore-submodules=none"])

(def ^{:stratum 0} config-proof-apply-args
  "Arguments of every `land!` apply. `--whitespace=nowarn` keeps
   `apply.whitespace` config from rewriting the lines a patch adds, or
   refusing them: the committed bytes land."
  ["apply" "--binary" "--whitespace=nowarn"])

(defn ^{:stratum 0} submodule-change
  "The anomaly for ENTRIES, `raw-entries`, that change a submodule's
   revision, or nil. An uncommitted change cannot carry a revision, so
   `git apply` would leave it out."
  [entries]
  (when-let [paths (seq (keep #(when (contains? (:modes %) merge-git/gitlink-mode) (:path %))
                              entries))]
    (anomaly/anomaly :unsupported
                     (messages/t :dag/combined-submodule-change {:paths (str/join ", " paths)})
                     {:combined/submodules (vec paths)})))

(def ^{:stratum 0} status-args
  "The `git status` whose output `clean-commit` reads. The last two keep
   config from hiding a change. fsmonitor is off because `status` starts the
   program `core.fsmonitor` names, and a task's worktree shares the config
   that sets it with the host."
  ["-c" "core.fsmonitor=false" "status" "--porcelain=v2" "--branch" "--untracked-files=normal" "--ignore-submodules=none"])

(defn ^{:stratum 0} clean-commit
  "The commit a checkout is at, read from STATUS, the output of
   `status-args`. Nil when STATUS lists a change: every line that is not a
   `# ` header is one."
  [status]
  (let [lines (str/split-lines status)]
    (when (every? #(str/starts-with? % "# ") lines)
      (some #(second (re-matches #"# branch\.oid (\S+)" %)) lines))))

(defn ^{:stratum 0} one-task?
  "True when landing COMBINED gives the tree one task's own verify ran on:
   it has one leaf, whose branch holds the work of every task that leaf
   depends on, and BASE, the merge base of its commit and the checkout, is
   COMMIT, the one the checkout is at. COMMIT is nil when the checkout has
   changes of its own or git could not say."
  [combined base commit]
  (and (= 1 (count (:combined/leaves combined)))
       (= base commit)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} combine!
  "The combined output of a DAG whose tasks in COMPLETED-IDS finished:

   - `{:combined/status :ready :branch :commit-sha :combined/leaves}` once
     the leaves' branches merge
   - `{:combined/status :unavailable :combined/missing ids}` when a task
     finished in an earlier attempt (CONTEXT's :pre-completed-ids): this
     attempt has no branch of its work, and a task after it started without
     that work
   - the merge's anomaly when the branches do not merge. A conflict is not
     resolved (`no-resolution-budget`): a resolution would be in the
     combined commit and in no task's branch or pull request
   - nil when no task completed, or no leaf has a branch in CONTEXT's
     registry: a leaf that ran in this attempt without one ran without a
     worktree, so there is no branch of it to merge"
  [context tasks-map completed-ids]
  (let [leaves   (leaf-task-ids tasks-map completed-ids)
        registry (some-> (:dag/branch-registry context) deref)
        branched (filterv #(dag/lookup-branch registry %) leaves)
        earlier  (vec (sort-by str (:pre-completed-ids context)))]
    (cond
      (seq earlier)     {:combined/status :unavailable :combined/missing earlier}
      (empty? branched) nil
      :else
      (let [merged (dag-merge/merge-parent-branches!
                    (update context :dag/resolution-overrides
                            assoc :budget no-resolution-budget)
                    {:task/id combined-task-id :task/deps branched})]
        (if (dag/ok? merged)
          (assoc (select-keys (:data merged) [:branch :commit-sha])
                 :combined/status :ready
                 :combined/leaves branched)
          merged)))))

(defn ^{:stratum 1} land!
  "Apply the changes COMBINED's commit made since its common ancestor with
   WORKTREE's HEAD to WORKTREE, uncommitted. All or nothing: when the
   changes do not apply, or change a submodule's revision, the checkout is
   left as it was. Returns `{:combined/files paths}`, with
   `:combined/one-task? true` when `one-task?` holds, or an anomaly."
  [worktree combined]
  (let [sha  (:commit-sha combined)
        base (merge-git/run-git worktree "merge-base" "HEAD" sha)]
    (if-not (zero? (:exit base))
      (git-failure :conflict :dag/combined-no-base {:sha sha} base)
      (let [from    (str/trim (:out base))
            status  (apply merge-git/run-git worktree status-args)
            commit  (when (zero? (:exit status)) (clean-commit (:out status)))
            mark    (when (one-task? combined from commit) {:combined/one-task? true})
            raw     (apply merge-git/run-git worktree "diff" "--raw" "--no-renames"
                           (conj config-proof-diff-args from sha))
            entries (raw-entries (:out raw))
            blocked (submodule-change entries)
            patch   (apply merge-git/run-git worktree "diff" "--binary" "--no-color" "--no-ext-diff"
                           "--src-prefix=a/" "--dst-prefix=b/"
                           (conj config-proof-diff-args from sha :out-enc :bytes))]
        (cond
          (not (zero? (:exit raw)))   (git-failure :fault :dag/combined-landing-failed {} raw)
          (not (zero? (:exit patch))) (git-failure :fault :dag/combined-landing-failed {} patch)
          (empty? entries)            (merge {:combined/files []} mark)
          blocked                     blocked
          :else
          (let [check (apply merge-git/run-git worktree
                             (conj config-proof-apply-args "--check" :in (:out patch)))]
            (if-not (zero? (:exit check))
              (git-failure :conflict :dag/combined-does-not-apply {} check)
              (let [applied (apply merge-git/run-git worktree
                                   (conj config-proof-apply-args :in (:out patch)))]
                (if (zero? (:exit applied))
                  (merge {:combined/files (mapv :path entries)} mark)
                  (git-failure :fault :dag/combined-landing-failed {} applied))))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-combined-output
  "RESULT, a finished DAG's result, with its tasks' combined output under
   :combined-output when the DAG succeeded, some task completed, and
   CONTEXT's caller lands that output (:dag/combine-output?)."
  [result context tasks-map completed-ids]
  (if-let [combined (and (:dag/combine-output? context)
                         (:success? result)
                         (combine! context tasks-map completed-ids))]
    (assoc result :combined-output combined)
    result))

(defn ^{:stratum 2} land-combined!
  "Land COMBINED, a DAG result's :combined-output, in WORKTREE. Returns nil
   when there is nothing to land, `land!`'s result once landed,
   COMBINED itself when it is :unavailable, or an anomaly: the merge's,
   or the landing's."
  [worktree combined]
  (cond
    (nil? combined)                                 nil
    (anomaly/any-anomaly? combined)                 combined
    (= :unavailable (:combined/status combined))    combined
    :else                                           (land! worktree combined)))

(comment ::dag-combined-output)
