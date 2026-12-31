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
(ns ai.miniforge.pr-lifecycle.review-scheduler
  "Auto-trigger plumbing for the N13 Standards Reviewer (#818).

   Provides the small surface needed by the `pr review-monitor` CLI
   command to decide which PRs need a fresh standards review and to
   run that review against an ephemeral worktree pinned to the PR's
   head SHA.

   Layer 0: GH-side existing-review detection (uses `github/review-marker`)
   Layer 1: per-PR ephemeral worktree management
   Layer 2: review-needs predicate"
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase.origin-config :as origin-config]
   [ai.miniforge.pr-lifecycle.gh-output :as gh-output]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import (java.io IOException)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-gh
  [args worktree-path]
  (try
    (let [r (apply process/shell
                   {:dir (str worktree-path)
                    :out :string :err :string :continue true}
                   args)]
      (if (zero? (:exit r))
        (dag/ok {:output (str/trim (:out r ""))})
        (dag/err :gh-command-failed (str/trim (:err r ""))
                 {:exit-code (:exit r) :command (vec args)})))
    (catch Exception e
      (dag/err :gh-exception (.getMessage e)))))

(defn- ^{:stratum 0} posted-by?
  "True when `review`, one of gh's review objects, was posted by the login
   `reviewer`. Logins are compared ignoring case, as GitHub treats them,
   one character at a time, so the JVM's locale does not change the
   result; a nil `reviewer` matches no review."
  [reviewer review]
  (let [login (get-in review [:user :login])]
    (and (string? reviewer) (string? login)
         (.equalsIgnoreCase ^String reviewer ^String login))))

(defn- ^{:stratum 0} review-list?
  "True when `items`, gh's reviews as parsed, is a list of review objects."
  [items]
  (and (sequential? items) (every? map? items)))

(defn- ^{:stratum 0} unreadable-reviews
  "The error for the review pages `joined` into one list: a
   :json-parse-error with the parser's position when reading threw `e`, an
   IOException, else, `e` nil included, JSON that is not a list of review
   objects. It describes `joined` without quoting it."
  [joined e]
  (if (instance? IOException e)
    (gh-output/parse-failure joined e :json-parse-error)
    (gh-output/unreadable joined (msg/system-t :review/unusable-review-list) {})))

;; Per-PR ephemeral worktree
(defn- ^{:stratum 0} git-sh
  "Run a git subcommand from `repo` with no hook
   (`git-dir/hooks-disabled-args`) and return DAG result. Args are the
   trailing args after `git -C <repo>`. A relative `core.hooksPath` names
   a directory in a working tree, so a hook there can be PR content. No
   variable that names another repository reaches git, and it reads each
   object as stored (`release/pinned-object-args`), not a replacement."
  [repo & args]
  (try
    (let [r (apply process/shell
                   {:dir (str repo) :env (merge (release/local-git-env) release/pinned-object-env)
                    :out :string :err :string :continue true}
                   "git" (concat release/pinned-object-args git-dir/hooks-disabled-args ["-C" (str repo)] args))]
      (if (zero? (:exit r))
        (dag/ok {:output (str/trim (:out r ""))})
        (dag/err :git-command-failed (str/trim (:err r ""))
                 {:exit-code (:exit r) :args (vec args)})))
    (catch Exception e
      (dag/err :git-exception (.getMessage e)))))

;; Review-needs predicate
(defn ^{:stratum 0} pr-needs-review?
  "Pure predicate. Returns true when `pr` (a `:pr/sha`-bearing map
   from `pr-poller/poll-open-prs`) has no entry in `existing-shas`
   (the set returned by `existing-review-shas`)."
  [pr existing-shas]
  (let [sha (:pr/sha pr)]
    (and (string? sha)
         (not (contains? (or existing-shas #{}) sha)))))

(defn- ^{:stratum 0} config-checked
  "dag/ok while git runs no program at `dir` but the operator's
   (`origin-config/checked`), else dag/err with the reason."
  [dir]
  (let [{:keys [error] :as checked} (origin-config/checked (str dir))]
    (if (dag/ok? checked)
      checked
      (dag/err :review-config-refused (:message error)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} existing-review-shas
  "Return a `(dag/ok #{sha …})` of head SHAs for which we've already
   posted a standards review on `pr-number`. A review counts when its
   body contains `review-marker` and it was posted by the login
   `reviewer` (`posted-by?`), the one this monitor posts as.

   Uses `gh api repos/{owner}/{repo}/pulls/<n>/reviews --paginate`
   so the calling worktree's git remote provides the {owner}/{repo}
   resolution. Output that is not JSON gives a :json-parse-error with the
   parser's position, and JSON that is not a list of review objects gives
   :gh-output-unparseable. Both describe the pages joined into one list:
   its size, and the position in it. Neither quotes the output."
  [worktree-path pr-number reviewer]
  (let [endpoint (str "repos/{owner}/{repo}/pulls/" pr-number "/reviews")
        result   (run-gh ["gh" "api" endpoint "--paginate"] worktree-path)]
    (if (dag/ok? result)
      ;; --paginate may emit multiple JSON arrays back-to-back;
      ;; concat by replacing "][" with ",".
      (let [joined (str/replace (:output (:data result)) #"\]\s*\[" ",")]
        (try
          (let [items (if (str/blank? joined) []
                          (json/parse-string-strict joined true))]
            (if (review-list? items)
              (dag/ok (into #{}
                            (comp
                             (filter (fn [r]
                                       (and (posted-by? reviewer r)
                                            (some-> (:body r)
                                                    (str/includes? github/review-marker)))))
                             (keep :commit_id))
                            items))
              (unreadable-reviews joined nil)))
          (catch Exception e
            (unreadable-reviews joined e))))
      result)))

(defn ^{:stratum 1} fetch-pr-head!
  "Fetch the PR head into a stable local ref so an ephemeral worktree
   can check it out without racing FETCH_HEAD. Ref shape is
   `refs/miniforge-review/pr-<n>`. Submodules are not fetched: each has a
   config of its own, which is not checked. Returns DAG result."
  [base-repo pr-number]
  (dag/when-let-ok [_checked (config-checked base-repo)]
    (git-sh base-repo "fetch" "--no-recurse-submodules" "origin"
            (str "+refs/pull/" pr-number "/head:refs/miniforge-review/pr-" pr-number))))

(defn ^{:stratum 1} add-pr-worktree!
  "Create a detached-HEAD worktree at `sha` rooted under `tmp-dir`. The
   config is checked before the worktree is added, and there before its
   files are written: it can include a file for that worktree alone.
   Returns DAG result with `:worktree-path`."
  [base-repo sha tmp-dir]
  (dag/when-let-ok [_before (config-checked base-repo)
                    _added (git-sh base-repo "worktree" "add" "--detach" "--no-checkout" (str tmp-dir) sha)
                    _checked (config-checked tmp-dir)
                    _written (git-sh tmp-dir "reset" "--quiet" "--hard" "--no-recurse-submodules")]
    (dag/ok {:worktree-path (str tmp-dir)})))

(defn ^{:stratum 1} remove-pr-worktree!
  "Best-effort cleanup of a previously-added ephemeral worktree.
   Always attempts both `git worktree remove --force` AND filesystem
   delete so a half-created worktree doesn't leak."
  [base-repo worktree-path]
  (let [_ (git-sh base-repo "worktree" "remove" "--force" (str worktree-path))]
    (try (fs/delete-tree worktree-path) (catch Throwable _ nil))
    (dag/ok {:removed worktree-path})))

(defn ^{:stratum 1} partition-needs-review
  "Split a vector of `pr-poller`-shaped PR maps into
   `{:needs-review [...] :already-reviewed [...]}` against the
   `existing-shas-by-pr` map (keyed by `:pr/number`)."
  [prs existing-shas-by-pr]
  (reduce
   (fn [acc pr]
     (let [shas (get existing-shas-by-pr (:pr/number pr) #{})]
       (if (pr-needs-review? pr shas)
         (update acc :needs-review conj pr)
         (update acc :already-reviewed conj pr))))
   {:needs-review [] :already-reviewed []}
   prs))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-pr-worktree
  "Bracketing helper: fetch PR head, create an ephemeral detached
   worktree at that SHA under `/tmp/mf-review-<sha>-<uuid>`, invoke `f`
   with the worktree path + the resolved SHA, then clean up. Each call
   gets its own path, so two reviews of one SHA, as a URL review during
   `pr review-monitor`'s, neither replace nor remove each other's.

   `f` is called with `{:worktree-path string :sha string}` and may
   return any value, which is wrapped on success.

   Cleanup invariants:
   - On fetch failure: nothing to clean up (no worktree created).
   - On add failure: best-effort `remove-pr-worktree!` on `tmp`
     because `git worktree add` can leave a partial directory and/or
     a registered worktree entry even when it exits non-zero.
   - On `f` success or `f` exception: `try/finally` always runs
     `remove-pr-worktree!`.

   Returns:
   - On any setup failure: the failing DAG result.
   - On `f` success: `(dag/ok {:result <f-return> :sha <sha>})`.
   - On `f` exception: re-throws after cleanup."
  [base-repo pr-number sha f]
  (let [tmp     (fs/path (fs/temp-dir) (str "mf-review-" sha "-" (random-uuid)))
        fetch-r (fetch-pr-head! base-repo pr-number)]
    (if-not (dag/ok? fetch-r)
      fetch-r
      (let [add-r (add-pr-worktree! base-repo sha tmp)]
        (if-not (dag/ok? add-r)
          ;; Add failed — best-effort sweep of any partial leftover
          ;; before bubbling the typed error. `remove-pr-worktree!`
          ;; tolerates a missing worktree (git noop) + missing dir
          ;; (catch in delete-tree).
          (do (remove-pr-worktree! base-repo tmp)
              add-r)
          (try
            (let [r (f {:worktree-path (str tmp) :sha sha})]
              (dag/ok {:result r :sha sha}))
            (finally
              (remove-pr-worktree! base-repo tmp))))))))
