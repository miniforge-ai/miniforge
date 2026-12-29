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
(ns ai.miniforge.workflow.dag-merge-git
  "The two git-shell primitives shared across every dag-merge-* namespace
   (miniforge#1317 split). Kept separate so every consumer's own call
   graph stays shallow — a shared leaf like `run-git` contributes zero
   stratification depth to a file that merely requires it, versus
   nonzero depth if it were defined alongside its callers."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.subprocess.interface :as subprocess]
   [ai.miniforge.workflow.dag-merge-program-keys :as program-keys]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.runner-defaults :as runner-defaults]
   [clojure.java.shell :as shell]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gitlink-mode
  "The mode git records for a submodule's revision, in a tree or a diff."
  "160000")

(def ^{:stratum 0 :dynamic true} *deadline-ms*
  "The epoch millisecond a merge's git commands must end by: the run's
   deadline, which `dag-sub-workflow/merge-parents`, the combined
   output's merge (`dag-combined-output/combine!`) and its landing
   (`execution-dag/apply-dag-success`) bind for a run that has one
   (N11 §2.2). Nil runs git with no bound."
  nil)

(def ^{:stratum 0} stop-waits
  "How many times `subprocess/run-bounded` may wait its grace once a
   timeout passes: after SIGTERM, after SIGKILL, and for the stopped
   tree's output."
  3)

(def ^{:stratum 0} maintenance-off-args
  "Global git options that keep a merge step from starting auto
   maintenance on the host repository: in git 2.29 and later a commit or
   merge ends by starting `git maintenance run --auto` unless
   maintenance.auto is false, and older git starts `git gc --auto`, which
   gc.auto=0 stops."
  ["-c" "maintenance.auto=false" "-c" "gc.auto=0"])

(def ^{:stratum 0} no-lazy-fetch-args
  "The global git option that keeps a merge or landing step from fetching
   an object the repository lacks: in a partial clone git fetches a
   missing object from the promisor remote, through whatever transport its
   address names. With the option git sets GIT_NO_LAZY_FETCH for the git
   processes it starts too, and the step fails as git does for an object
   it cannot read. A git older than 2.45 does not know the option and
   refuses the step (`git-too-old`)."
  ["--no-lazy-fetch"])

(def ^{:stratum 0} hook-free-steps
  "The git steps the merge runs without the hook check, as `step-of`
   gives them. Each writes neither a ref nor the index, so it runs none of
   the hooks the config can define (hook.<name>.command, git 2.54 and
   later), which core.hooksPath does not turn off: `rev-parse`,
   `merge-base` and `cat-file` read objects and refs, `ls-files` reads the
   index, and `worktree prune` and `worktree remove` delete a worktree's
   files. The last two also let a refused merge remove its temp worktree.
   `worktree remove` stays hook-free only because the merge passes
   `--force`: without it git first runs a status in the worktree to check
   it is clean, and that status writes the index and runs
   post-index-change. Every other step is checked, so a step added later is
   checked until it is put here."
  #{["rev-parse"] ["merge-base"] ["cat-file"] ["ls-files"]
    ["worktree" "prune"] ["worktree" "remove"]})

(def ^{:stratum 0} program-free-steps
  "The git steps the merge runs without any config check: the two that
   remove a merge's temp worktree, so a refused merge still cleans up. A
   step that reads objects can fetch a missing one in a partial clone,
   which runs the transport the config names, so the program check covers
   every other step."
  #{["worktree" "prune"] ["worktree" "remove"]})

(defn ^{:stratum 0} cleanup-deadline-ms
  "The deadline a merge's cleanup git steps run by, for a merge under
   DEADLINE-MS: that deadline, or GRACE-MS from now when that is later,
   so a cleanup past the deadline still runs, for a bounded time. Nil
   without a deadline."
  [deadline-ms grace-ms]
  (some-> deadline-ms (max (+ (clock/now-ms) grace-ms))))

(defn ^{:stratum 0} host-repo-path
  "Resolve the host repository path for orchestrator-level git operations.
   Falls back through the standard context keys orchestrators populate."
  [context]
  (or (get context :execution/repo-path)
      (get-in context [:execution/environment-metadata :repo-path])
      (get context :execution/worktree-path)
      (System/getProperty "user.dir")))

(defn ^{:stratum 0} deadline-passed
  "The result of a step not started because DEADLINE-MS has passed: exit
   -1 and `:dag.merge/git-deadline-passed`. Nil without a deadline or
   before it."
  [deadline-ms]
  (when (and deadline-ms (<= deadline-ms (clock/now-ms)))
    {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)}))

(defn ^{:stratum 0} step-of
  "The git step ARGS run: the subcommand, and for `worktree` the one after
   it."
  [args]
  (vec (take (if (= "worktree" (first args)) 2 1) args)))

(defn ^{:stratum 0} refusal
  "A step's result without running it: exit -1, ERR, and :config-refusal
   with STEP, the HOOK-KEYS and the PROGRAM-KEYS."
  [step err hook-keys program-keys]
  {:exit           -1
   :out            ""
   :err            err
   :config-refusal {:step step :hook-keys hook-keys :program-keys program-keys}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} git-too-old
  "RESULT, git's `{:exit :out :err}`, marked `:git/too-old? true` with
   :err the :dag.merge/git-too-old text when git refused
   `no-lazy-fetch-args` as an unknown option (exit 129), so the step's
   failure names the git it needs; any other RESULT unchanged."
  [result]
  (if (and (= 129 (:exit result)) (str/includes? (str (:err result)) (first no-lazy-fetch-args)))
    (assoc result :err (messages/t :dag.merge/git-too-old) :git/too-old? true)
    result))

(defn ^{:stratum 1} config-refusal
  "Nil when ARGS, a merge step's git arguments, run a step in
   `program-free-steps`, or when the config git reads in CWD
   (`release/repository-config-keys`, local and worktree scopes) sets no
   hook key (`release/hook-key?`, the check `push-commit!` makes), unless
   the step is in `hook-free-steps`, and no key `program-keys/refused-key?`
   refuses. Otherwise the step's result without running it (`refusal`),
   each key once and without the user and password an address in it can
   hold: the hook keys, or else the program keys, or neither when git
   could not list that config, with the listing's message as :err. Under `*deadline-ms*` the listing runs at
   most until the deadline, and a listing that fails once it has passed
   gives `deadline-passed`."
  [cwd args]
  (when-let [step (let [step (step-of args)] (when-not (program-free-steps step) step))]
    (let [listed (release/repository-config-keys (str cwd) pr-lifecycle/hooks-disabled-git-args
                                                 (some-> *deadline-ms* (- (clock/now-ms))))
          ks     (distinct (get listed :config/keys))
          shown  #(mapv pr-lifecycle/config-key-without-userinfo (filter % ks))
          hooks  (if (hook-free-steps step) [] (shown release/hook-key?))
          progs  (shown program-keys/refused-key?)
          step   (str/join " " step)]
      (cond
        (not (:success? listed))
        (or (deadline-passed *deadline-ms*) (refusal step (:error listed) [] []))

        (seq hooks)
        (refusal step (messages/t :dag.merge/config-hooks {:step step :keys (str/join ", " hooks)}) hooks [])

        (seq progs)
        (refusal step (messages/t :dag.merge/config-programs {:step step :keys (str/join ", " progs)}) [] progs)))))

(defn- ^{:stratum 1} run-git-by
  "Git in `cwd` with `args` and the environment ENV, stopped by
   DEADLINE-MS. Not started once it has passed. Each of the stop's waits
   (`stop-waits`) gets the grace
   `runner-defaults/merge-git-stop-grace-ms`, at most a quarter of the
   time left, and all of them come out of the time left. So git gets
   SIGTERM before the deadline and time to remove its lock files, then
   SIGKILL, and the waits for the killed tree and its output still end
   by the deadline. At least a quarter of the time left goes to git, so
   its timeout is never below 1 ms. Returns `{:exit :out :err}`, exit -1
   when git did not exit on its own."
  [deadline-ms cwd args env]
  (let [left (- deadline-ms (clock/now-ms))]
    (if (<= left 0)
      {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)}
      (let [grace (min (runner-defaults/merge-git-stop-grace-ms) (quot left (inc stop-waits)))
            {:keys [outcome exit out err]} (subprocess/run-bounded (into ["git" "-C" cwd] args)
                                                                   {:timeout-ms (- left (* stop-waits grace))
                                                                    :grace-ms   grace
                                                                    :env        env})]
        (case outcome
          :exited    {:exit exit :out out :err err}
          :timed-out {:exit -1 :out (or out "") :err (messages/t :dag.merge/git-deadline-passed)}
          {:exit -1 :out (or out "") :err (messages/t :dag.merge/git-stopped {:outcome (name outcome)})})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-git
  "Invoke git in `cwd` with `args`, the hooks directory's hooks off
   (`pr-lifecycle/hooks-disabled-git-args`): a merge checks out what
   agents wrote, and when core.hooksPath is a path in the checkout, a hook
   they wrote would run here. Only a step in `hook-free-steps` runs while
   the config sets a hook key or cannot be listed (`config-refusal`), and
   no step starts auto maintenance (`maintenance-off-args`). Git starts
   with `release/local-git-env`, the environment the check's git starts
   from, without the variables that bind git to a repository, and fetches
   no missing object (`no-lazy-fetch-args`, `git-too-old`). Returns
   `{:exit :out :err}` matching `clojure.java.shell/sh`. Defensive against
   shell exceptions so callers can branch on `:exit` rather than wrapping
   in try/catch. With `*deadline-ms*` bound, git is stopped at that
   deadline, and once it has passed neither the check nor git starts
   (`deadline-passed`). ARGS are then git's arguments only: no
   `clojure.java.shell/sh` option such as `:in`."
  [cwd & args]
  (or (deadline-passed *deadline-ms*)
      (config-refusal cwd args)
      (let [args (concat pr-lifecycle/hooks-disabled-git-args maintenance-off-args no-lazy-fetch-args args)]
        (try
          (let [env (release/local-git-env)]
            (git-too-old (if-let [deadline-ms *deadline-ms*]
                           (run-git-by deadline-ms cwd args env)
                           (apply shell/sh "git" "-C" cwd (concat args [:env env])))))
          (catch Exception e
            {:exit -1 :out "" :err (or (ex-message e) (.getName (class e)))})))))
