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
(ns ai.miniforge.phase-software-factory.implement-context
  "Inputs the implement phase reads from the execution context.

   The worktree path, the files in scope and their contents (from the
   cache, the context pack, a task capsule or disk), the context pack, the
   task base refs the artifact collector diffs against, review feedback and
   handoffs, prior gate warnings, gate and verify failures, and the streaming
   callback, peer advice and backend keyword `enter-implement` wires into the
   agent call. Split out of `implement` (rule 210 layer budget)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.interface.gate :as phase-gate]
   [ai.miniforge.phase.interface.task-base :as task-base]
   [ai.miniforge.phase-software-factory.capsule-checkout :as capsule-checkout]
   [ai.miniforge.phase-software-factory.implement-probes-config :as probes-config]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.run-control :as run-control]
   [ai.miniforge.phase-software-factory.implement-verify-output :as verify-output]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.agent.interface.protocols.messaging :as messaging]
   [ai.miniforge.context-pack.interface :as context-pack]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.repo-index.interface :as repo-index]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.workflow.interface.checkout :as checkout]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private current-head-ref
  "Git ref for the currently acquired promoted workspace."
  "HEAD")

(defn ^{:stratum 0} build-context-pack
  "The implement phase's context pack, from an index of the repository at
   WORKTREE-PATH read with INDEX-OPTS (`repo-index/build-index`):
   `{:source :commit}` for a governed run, so the pack is read from the
   blobs of HEAD's tree, and nil for a local run, so it is read from the
   worktree. With no pack, an `:unavailable` anomaly whose data names the
   cause as :implement/cause: `:scan-failed` when the scan gives no index,
   `:search-index-failed` when the search index is an anomaly, and
   `:pack-build-failed` when a step throws. A pack with no search results
   would check fewer files against the capsule (`pack-paths`). An Error
   propagates, and so does an interrupt, whether it was thrown or left as
   the thread's flag."
  [worktree-path files-in-scope index-opts]
  (let [built (try+
                (if-let [index (repo-index/build-index worktree-path index-opts)]
                  (let [search-index (repo-index/build-search-index index)]
                    (if (anomaly/anomaly? search-index)
                      :search-index-failed
                      (context-pack/->pack-context
                       index
                       (context-pack/build-pack :implement index
                                                {:files-in-scope files-in-scope
                                                 :search-index search-index
                                                 :search-query (when (seq files-in-scope)
                                                                 (first files-in-scope))}))))
                  :scan-failed)
                (catch Object _
                  (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
                    (cleanup/propagate! fatal))
                  :pack-build-failed))]
    ;; read-blobs! returns a cancelled commit scan's interrupt as nil, with the thread's flag set.
    (when (.isInterrupted (Thread/currentThread))
      (cleanup/propagate! (InterruptedException.)))
    (if (keyword? built)
      (anomaly/sub-anomaly :unavailable :anomalies.phase/context-pack-unbuilt
                           (messages/t :implement/context-pack-unbuilt {:cause (name built)})
                           {:implement/cause built})
      built)))

(defn- ^{:stratum 0} resolve-worktree-path-result
  "Resolve the worktree path from execution context, returning a path or a
   canonical anomaly. Do not fall back to the host filesystem when no
   environment has been acquired."
  [ctx]
  (or (get ctx :execution/worktree-path)
      (anomaly/sub-anomaly :invalid-input
                           :anomalies.phase/enter-failed
                           (messages/t :implement/no-worktree)
                           {:ctx-keys (vec (keys ctx))})))

(defn ^{:stratum 0} resolve-files-in-scope
  "The files whose contents implement shows for INPUT: the first of its
   `:context :files-in-scope`, where the CLI runner puts a spec run's
   reference files, its own `:files-in-scope`, where
   `dag-sub-workflow/task-sub-input` puts a DAG task's files, and its
   intent's `:scope`. A DAG task's files count only as a non-empty
   collection, as `build-implement-task` reads them; a hand-written plan's
   scalar is not a list of paths."
  [input]
  (let [task-paths (:files-in-scope input)]
    (or (get-in input [:context :files-in-scope])
        (when (and (coll? task-paths) (seq task-paths)) task-paths)
        (get-in input [:intent :scope]))))

(defn ^{:stratum 0} resolve-review-feedback
  "Extract review feedback from phase results."
  [ctx]
  (or (get-in ctx [:execution/phase-results :review :result :output :review/feedback])
      (get-in ctx [:execution/phase-results :review :result :output :review/issues])))

(defn ^{:stratum 0} resolve-phase-handoff
  "Resolve the current review repair handoff targeting implement."
  [ctx]
  (get-in ctx [:execution/phase-results :review :phase/handoff]))

(defn ^{:stratum 0} assoc-optional-task-fields
  "Conditionally assoc repo-map and knowledge-context onto a task."
  [task pack-ctx kb-context]
  (cond-> task
    (:repo-map-text pack-ctx)
    (assoc :task/repo-map (:repo-map-text pack-ctx))
    kb-context
    (assoc :task/knowledge-context kb-context)))

(defn ^{:stratum 0} create-streaming-callback
  "Create a streaming callback for agent output if event-stream is available."
  [ctx]
  (phase/create-streaming-callback ctx :implement))

(defn ^{:stratum 0} collect-peer-advice
  "Collect peer messages for the implementer agent if a message router is available."
  [ctx]
  (when-let [msg-router (:message-router ctx)]
    (try
      (let [msgs (messaging/get-messages-for-agent msg-router :implementer (:execution/id ctx))]
        (when (seq msgs)
          {:peer-messages (vec msgs)}))
      (catch Exception _e nil))))

(defn ^{:stratum 0} resolve-backend-keyword
  "Best-effort resolution of the configured LLM backend keyword from ctx.

   The live llm-backend client carries the keyword on its config at
   `[:llm-backend :config :backend]` — the canonical location elsewhere in
   the codebase (see agent/core) — so that wins. Falls back to the various
   user/self-healing config :llm maps, then :unknown."
  [ctx]
  (or (get-in ctx [:llm-backend :config :backend])
      (get-in ctx [:execution/opts :llm-backend :config :backend])
      (get-in ctx [:user-config :llm :backend])
      (get-in ctx [:config :llm :backend])
      (get-in ctx [:llm :backend])
      :unknown))

(defn ^{:stratum 0} prior-gate-failures
  "Structured gate errors from the prior denied attempts that redirected
   here, implement's own first, then verify's. Verify's gates (:tests-pass,
   :policy-verify) deny on the verify result and redirect to implement, and
   their errors travel the same [:phase/gate-failures] channel — so the
   failing tests reach the implementer as a denial, not only as test output.
   Checks that never finished are left out: they found nothing to fix.
   nil when no prior denial exists."
  [ctx]
  (->> [:implement :verify]
       (mapcat #(get-in ctx [:execution/phase-results % :phase/gate-failures]))
       phase-gate/code-failures
       seq))

(defn ^{:stratum 0} prior-gate-warnings
  "The warnings implement's own gates raised on its prior attempt, whether
   they passed or denied it: a warning never denies, so a later attempt is
   the implementer's one chance to see it. Verify's are left out; its
   policy gates warn on findings outside the forms a change edits, which
   the task does not ask it to fix. nil when there are none."
  [ctx]
  (seq (get-in ctx [:execution/phase-results :implement :phase/gate-warnings])))

(defn ^{:stratum 0} with-prior-retry-state
  "ctx with `[:phase :iterations]` and `[:phase :last-error]` restored from
   the prior implement attempt when it ended `:retrying`; else ctx as is."
  [ctx]
  (let [prior (get-in ctx [:execution/phase-results :implement])]
    (cond-> ctx
      (phase/retrying? prior)
      (update :phase merge (select-keys prior [:iterations :last-error])))))

(defn- ^{:stratum 0} gate-error-pairs
  "[gate error] for each error of each gate failure, in order. Denials are
   compared one error at a time: a gate's error list changes between rounds."
  [gate-failures]
  (for [{:keys [gate errors]} gate-failures
        error errors]
    [gate error]))

(defn- ^{:stratum 0} gate-run->failure
  [run]
  (let [gate   (ffirst run)
        errors (mapv second run)]
    {:gate gate :errors errors}))

(defn ^{:stratum 0} test-failure-evidence?
  "A gate can deny after tests passed or without a test result. Preserve
   runner errors even when a command failed before it counted any tests."
  [verify-result]
  (let [{:keys [status metrics]} (:result verify-result)]
    (or (= :error status)
        (seq (:failures metrics))
        (some pos-int? [(:fail-count metrics) (:error-count metrics)]))))

(defn ^{:stratum 0} build-verify-failures
  "Extract lean verify-failure data from phase results.
   In the environment model, test metrics are in :result :metrics."
  [verify-result]
  (let [metrics  (get-in verify-result [:result :metrics])
        failures (get metrics :failures [])]
    {:test-results (cond-> {:pass-count (get metrics :pass-count 0)
                            :fail-count (get metrics :fail-count 0)
                            :summary    (get-in verify-result [:result :summary])}
                     (pos-int? (:error-count metrics)) (assoc :error-count (:error-count metrics))
                     (seq failures) (assoc :failing-tests (mapv :test failures)))
     :test-output (verify-output/failure-focused-output failures (get metrics :test-output))}))

(defn ^{:stratum 0} capsule-git
  "The trimmed output of COMMAND, a git command line, run in CAPSULE's
   checkout (`capsule-checkout/capsule-target`) within
   :implement/capsule-git-timeout-ms, cut to the run's DEADLINE-MS
   (`probes-config/probe-timeout-ms`). Nil when no time is left, and no git
   starts, or when it exits non-zero, runs past that deadline or throws.
   The executor stops the command at that deadline, but waits for the
   runtime CLI up to its grace, about 12 s, longer, as for every capsule
   command: a stalled runtime can return here after the run's deadline."
  [{:keys [execute-fn executor env-id workdir]} deadline-ms command]
  (try+
    (let [timeout-ms (probes-config/probe-timeout-ms (:implement/capsule-git-timeout-ms probes-config/probes)
                                                     deadline-ms)
          result     (when timeout-ms
                       (execute-fn executor env-id command {:workdir workdir :timeout-ms timeout-ms}))]
      ;; The command transport returns a cancelled run's interrupt as a
      ;; result, with the thread's flag set, instead of throwing it.
      (when (.isInterrupted (Thread/currentThread))
        (cleanup/propagate! (InterruptedException.)))
      (when (zero? (get-in result [:data :exit-code] 1))
        (str/trim (get-in result [:data :stdout] ""))))
    ;; An Error, or a cancelled run's interrupt, even as the cause of the
    ;; exec's own exception, is not a git that failed.
    (catch Object _
      (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cleanup/propagate! fatal))
      nil)))

(defn ^{:stratum 0} host-git
  "The trimmed output of git with ARGS in the host worktree at
   WORKTREE-PATH, run with `release-executor/run-bounded` within
   :implement/host-git-timeout-ms, cut to the run's DEADLINE-MS
   (`probes-config/probe-timeout-ms`). Nil when no time is left, and no git
   starts, or when it exits non-zero, runs past that deadline or throws. An
   interrupt is rethrown. git runs with
   `release-executor/local-git-env`: a git hook exports GIT_DIR and
   GIT_WORK_TREE, and a git that inherits them reads the hook's
   repository instead. fsmonitor is off: the worktree shares the host
   checkout's config, and `status` would start the program it names.
   GIT_OPTIONAL_LOCKS=0 keeps `status` from writing the refreshed index,
   which would run a post-index-change hook. `--work-tree=.` makes git read
   the files under WORKTREE-PATH, which `repo-index` reads, whatever
   `core.worktree` in that config names. `--no-replace-objects` reads the
   commits and trees the ids name, not the replacements a refs/replace ref
   gives them, as `repo-index`'s git and the capsule's do, so all three
   read the same tree."
  [worktree-path deadline-ms & args]
  (try+
    (let [timeout-ms (probes-config/probe-timeout-ms (:implement/host-git-timeout-ms probes-config/probes)
                                                     deadline-ms)
          {:keys [exit out]}
          (when timeout-ms
            (release-executor/run-bounded (into ["git" "-C" (str worktree-path) "-c" "core.fsmonitor=false"
                                                 "--work-tree=." "--no-replace-objects"]
                                                args)
                                          {:env        (release-executor/local-git-env)
                                           :extra-env  {"GIT_OPTIONAL_LOCKS" "0"}
                                           :timeout-ms timeout-ms}))]
      ;; run-bounded sets the thread's flag for an interrupt, and an
      ;; interrupt during its cleanup after the deadline sets it on the
      ;; timed-out result too.
      (when (.isInterrupted (Thread/currentThread))
        (cleanup/propagate! (InterruptedException.)))
      (when (= 0 exit) (str/trim out)))
    (catch Object _
      (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cleanup/propagate! fatal))
      nil)))

(defn ^{:stratum 0} pack-paths
  "The files whose contents PACK-CTX's context pack holds: its files and
   its search results' files."
  [pack-ctx]
  (let [pack (:context-pack pack-ctx)]
    (into [] (comp (keep :path) (distinct)) (concat (:files pack) (:search-results pack)))))

(def ^{:stratum 0} differing-paths-shown
  "The most paths a no-pack warning names of those `pack-differences`
   gives; it gives their count too, so the event stays small."
  10)

(defn ^{:stratum 0} no-pack-cause
  "Why a governed implement has no context pack, from ELIGIBLE
   (`context-source`), BUILT (`build-context-pack`'s result, nil when no
   pack was built) and DIFFERENCES (`pack-differences`'s): the
   checkouts are not both clean at one commit, or a probe could not say
   (`:no-common-commit`); the cause BUILT names; the capsule could not
   hash the pack's files (`:capsule-hash-failed`); some differ from the
   blobs the pack was read from (`:files-differ`); or a checkout changed
   while the pack was built (`:checkout-changed`)."
  [eligible built differences]
  (cond
    (not= :worktree eligible) :no-common-commit
    (anomaly/anomaly? built)  (get-in built [:anomaly/data :implement/cause])
    (nil? differences)        :capsule-hash-failed
    (seq differences)         :files-differ
    :else                     :checkout-changed))

(defn ^{:stratum 0} resolve-existing-files
  "Load the files in scope from the capsule for a governed run, else from
   the context pack or disk. A governed run reads them from the capsule's
   checkout, confined to it (`capsule-checkout/load-files-in-scope`), and
   never takes the pack's files: the pack is read from the host
   worktree's commit, the base, not the checkout the agent edits."
  [ctx pack-ctx worktree-path files-in-scope]
  (if-let [capsule (capsule-checkout/capsule-target ctx worktree-path)]
    (capsule-checkout/load-files-in-scope capsule files-in-scope {})
    (or (:existing-files pack-ctx)
        (phase/load-files-in-scope worktree-path files-in-scope))))

(defn ^{:stratum 0} git-command
  "The command line that runs git with ARGS, each quoted, in a capsule.
   Three options come before them. `--no-optional-locks`, git's form of
   GIT_OPTIONAL_LOCKS=0 (git 2.15 and later), keeps `status` from writing
   the refreshed index, which runs a post-index-change hook an earlier
   round may have installed; the hook could change the checkout after
   status read it clean. `--no-replace-objects` reads the commits and
   trees the ids name, not the replacements a refs/replace ref gives them.
   `--work-tree=.` makes status read the checkout it runs in: a
   `core.worktree` in the capsule's config would point it at another
   directory, which can be clean while the checkout is not."
  [args]
  (str/join " " (cons "git" (map agent/shell-quote (concat ["--no-optional-locks" "--no-replace-objects" "--work-tree=."]
                                                           args)))))

(def ^{:stratum 0} host-status-args
  "`checkout/status-args` with untracked files left out: the pack reads
   only the commit's tracked files (`repo-index/build-index` lists HEAD's
   tree). Its other options keep config from hiding a tracked change, a
   file mode or a submodule's commit included, as in the capsule."
  (replace {"--untracked-files=normal" "--untracked-files=no"} checkout/status-args))

(defn ^{:stratum 0} hidden-count-command
  "A command line that runs LISTING, a `git-command` of
   `checkout/index-args`, in the capsule and prints one number in place of
   the listing, so the listing does not cross the transport. grep counts the
   entries marked assume-unchanged (a lower-case letter) or skip-worktree
   (S), as `checkout/hides-file?` reads them, in the C locale, where [a-z]
   is only the lower-case letters. Each argument is quoted. What each
   outcome gives `capsule-head`:
   1. 0: no hidden entry, so the capsule's status decides.
   2. A number above 0: a hidden entry, so no commit and no map.
   3. A git that exits non-zero, after part of the listing too, even part
      of a line: a line feed, then a line `! git failed`, which is counted,
      so the number is above 0, and no map.
   4. A grep that is missing or fails (exit 2 or above): `test` fails, the
      command exits non-zero, `capsule-git` gives nil, and no map."
  [listing]
  (str "{ " listing " || { echo; echo " (agent/shell-quote "! git failed") "; }; }"
       " | LC_ALL=C grep -c -e " (agent/shell-quote "^[a-zS] ") " -e " (agent/shell-quote "^! ")
       "; test $? -le 1"))

(defn ^{:stratum 0} clean-commit
  "The commit STATUS, the output of `git status --porcelain=v2 --branch`,
   names, or nil when it lists a change, names no commit (`(initial)`, or
   no branch.oid line), or is nil."
  [status]
  (when status
    (let [lines (str/split-lines status)]
      (when (every? #(str/starts-with? % "# ") lines)
        (some #(second (re-matches #"# branch\.oid ([0-9a-f]+)" %)) lines)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} no-pack-warning
  "The data of the warning that a governed implement has no repository
   map: its CAUSE (`no-pack-cause`) and text from the catalog. For
   `:files-differ` it adds the first `differing-paths-shown` of
   DIFFERENCES and their count."
  [cause differences]
  (if (= :files-differ cause)
    (let [shown (vec (take differing-paths-shown differences))]
      {:message (messages/t :implement/context-differs {:paths (str/join ", " (map pr-str shown))
                                                        :count (count differences)})
       :implement/cause cause
       :implement/differing-paths shown
       :implement/differing-count (count differences)})
    {:message (messages/t :implement/context-from-capsule {:cause (name cause)})
     :implement/cause cause}))

(defn ^{:stratum 1} capsule-head
  "The commit `capsule`'s checkout is at, or nil when it holds uncommitted
   changes or git fails there. One status gives both, so a commit between
   two probes cannot pair one commit with another's status. Its options
   (`checkout/status-args`) keep the capsule's config from hiding a change,
   and an index entry marked skip-worktree or assume-unchanged, whose edits
   status does not report, counts as one: status runs only when the
   capsule counts none (`hidden-count-command`). Each probe's deadline is
   cut to DEADLINE-MS, the run's deadline; a stalled runtime can hold one
   past it (`capsule-git`)."
  [capsule deadline-ms]
  (when (= "0" (capsule-git capsule deadline-ms (hidden-count-command (git-command checkout/index-args))))
    (clean-commit (capsule-git capsule deadline-ms (git-command checkout/status-args)))))

(defn ^{:stratum 1} host-head
  "The commit the host worktree at `worktree-path` is checked out at, or
   nil when a tracked file there differs from it or git cannot say. The
   pack reads only the commit's tracked files (`repo-index/build-index`
   lists HEAD's tree), so an untracked file does not count
   (`host-status-args`). An index entry marked skip-worktree or
   assume-unchanged counts as a change, as in `capsule-head`. Each probe
   ends by DEADLINE-MS, the run's deadline (`host-git`)."
  [worktree-path deadline-ms]
  (when (false? (some-> (apply host-git worktree-path deadline-ms checkout/index-args) checkout/hides-file?))
    (clean-commit (apply host-git worktree-path deadline-ms host-status-args))))

(defn ^{:stratum 1} pack-differences
  "The files PACK-CTX's context pack holds (`pack-paths`) whose bytes in
   the capsule the governed CTX runs in are not the blob the pack's index
   lists for them (`:blob-sha`), in pack order: [] when all match or the
   pack holds no file. The capsule runs `git hash-object --no-filters`, so
   its ids are of the bytes on disk, whatever its checkout filters did. A
   path the index does not list differs. No host git runs and no host
   file is read: a governed pack is read from those blobs
   (`build-context-pack`). Nil when the capsule's git fails, for a missing
   file too, or prints another number of ids than there are paths."
  [ctx worktree-path pack-ctx]
  (let [paths (pack-paths pack-ctx)]
    (if (empty? paths)
      []
      (let [blob-of (into {} (map (juxt :path :blob-sha)) (get-in pack-ctx [:repo-index :files]))
            ids     (some-> (capsule-git (capsule-checkout/capsule-target ctx worktree-path)
                                         (run-control/run-deadline-ms ctx)
                                         (git-command (into ["hash-object" "--no-filters" "--"] paths)))
                            str/split-lines)]
        (when (= (count paths) (count ids))
          (into [] (comp (remove (fn [[path id]] (= id (get blob-of path)))) (map first))
                (map vector paths ids)))))))

(defn ^{:stratum 1} earlier-gate-failures
  "Gate errors from the run's denial history that `current` (the latest
   denials, from `prior-gate-failures`) does not already carry, oldest first,
   each once, as gate failures. Each round's fix can trip another rule;
   without the earlier denials the next attempt can undo a fix an earlier
   round asked for. nil when there are none."
  [ctx current]
  (let [shown (set (gate-error-pairs current))]
    (->> (:execution/gate-failure-history ctx)
         (mapcat :gate-failures)
         phase-gate/code-failures
         gate-error-pairs
         distinct
         (remove shown)
         (partition-by first)
         (map gate-run->failure)
         seq)))

(defn ^{:stratum 1} resolve-worktree-path
  "Boundary wrapper around the anomaly-returning
   `resolve-worktree-path-result`; retained for existing exception callers."
  [ctx]
  (let [result (resolve-worktree-path-result ctx)]
    (if (anomaly/anomaly? result)
      (throw (ex-info (:anomaly/message result)
                      (:anomaly/data result)))
      result)))

(defn- ^{:stratum 1} base-ref-candidates
  "Return candidate refs for collecting the promoted task artifact."
  [ctx]
  (letfn [(present-string? [value]
            (and (string? value) (not (str/blank? value))))
          (branch-refs [branch]
            (when (present-string? branch)
              [(str "refs/remotes/origin/" branch)
               (str "origin/" branch)
               (str "refs/heads/" branch)]))]
    (let [base-sha (get-in ctx [:execution/environment-metadata :base-sha])
          base-branch (or (get-in ctx [:execution/environment-metadata :base-branch])
                          (get-in ctx [:execution/opts :branch])
                          (get-in ctx [:execution/input :branch]))
          resume-workspace (get-in ctx [:execution/opts :resume-workspace])
          original-commit (get-in ctx [:execution/input :context :git-commit])
          original-branch (get-in ctx [:execution/input :context :git-branch])
          original-refs (concat (when (present-string? original-commit)
                                  [original-commit])
                                (branch-refs original-branch))
          resume-ranges (when resume-workspace
                          (map #(str % "..." current-head-ref) original-refs))]
      (into []
            (comp (filter present-string?) (distinct))
            (concat resume-ranges
                    [base-sha]
                    (branch-refs base-branch))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} context-source
  "Where implement takes its context pack from: `:worktree`, a context
   pack built from the host worktree at `worktree-path`, or `:capsule`, no
   pack. A local run's worktree is its workspace. A governed run
   (`capsule-checkout/capsule-target`) reads its files from the capsule
   either way (`resolve-existing-files`); the pack gives it the repository
   map. Its host worktree is a placeholder, cut on the host from a branch
   the host may not have, so the pack is built there only when both are
   clean at the same commit; a commit either side cannot read counts as
   not equal, and the host is probed only when the capsule gives one. A
   host file that differs from the commit counts too, though a governed
   pack is read from the commit's blobs (`build-context-pack`)."
  [ctx worktree-path]
  (if-let [capsule (capsule-checkout/capsule-target ctx worktree-path)]
    (let [deadline       (run-control/run-deadline-ms ctx)
          capsule-commit (capsule-head capsule deadline)]
      (if (and capsule-commit (= capsule-commit (host-head worktree-path deadline))) :worktree :capsule))
    :worktree))

(defn ^{:stratum 2} pack-at-capsule-commit?
  "Whether PACK-CTX, built from the host worktree at `worktree-path` once
   `context-source` gave :worktree, is of the commit the governed CTX's
   capsule is at. The scan resolves HEAD again, so a host commit after
   that check would leave a map of another tree.
   Both checkouts are probed again: each must still be clean at one
   commit, and the scanned tree (`:tree-sha`) must be that commit's. The
   capsule can still change after this probe, as after any other."
  [ctx worktree-path pack-ctx]
  (let [deadline (run-control/run-deadline-ms ctx)
        commit   (capsule-head (capsule-checkout/capsule-target ctx worktree-path) deadline)]
    (boolean
     (and commit
          (= commit (host-head worktree-path deadline))
          (= (get-in pack-ctx [:repo-index :tree-sha])
             (host-git worktree-path deadline "rev-parse" "--verify" (str commit "^{tree}")))))))

(defn ^{:stratum 2} task-base-refs
  "The task base refs to carry: the ones a previous implement attempt
   recorded (a resumed run restores them), else fresh candidates."
  [ctx]
  (or (task-base/recorded-refs ctx) (base-ref-candidates ctx)))
