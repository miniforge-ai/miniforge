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
(ns ai.miniforge.release-executor.git
  "Git operations for the release executor — host-mode backend.

   Provides shell-based git and gh CLI operations that run directly against
   the host working tree (babashka.process). This is the counterpart to
   sandbox.clj which routes operations through the DAG executor container.

   Used when :host-mode? is true (local-dogfood / no executor supplied).

   Calls that reach a remote (git fetch, git push, gh) go through
   `shell/run-bounded`: a deadline, empty stdin, and prompts disabled, so a
   stalled connection or a credential prompt fails the call instead of
   blocking the release phase. So do some local calls that read config,
   which a FIFO in the config can block: the push's config listing
   (`config-hooks-failure`), and `remote-branch-sha!`'s and
   `look-up-head`'s git calls (`bounded-exec!`). Other local git calls use
   process/shell through `shell/shell-unless-interrupted`, which starts
   nothing on an interrupted thread."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [babashka.fs :as fs]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; gh auth result helpers
(defn ^{:stratum 0} gh-unavailable
  "Create result for gh CLI not available."
  [error-msg]
  {:available? false :authenticated? false :error error-msg})

(defn ^{:stratum 0} gh-available-unauthenticated
  "Create result for gh CLI available but not authenticated."
  [error-msg]
  {:available? true :authenticated? false :error error-msg})

(defn ^{:stratum 0} gh-authenticated
  "Create result for gh CLI available and authenticated."
  [user]
  {:available? true :authenticated? true :user user})

;; Safety + credential helpers (host-mode parity with sandbox.clj)
(defn ^{:stratum 0} validate-safe-branch-name
  "Return nil when `branch` is safe to pass as a git/gh argument, else a
   shell-failure result. Mirrors sandbox/validate-safe-branch-name: allows
   only [A-Za-z0-9._/-] (the set git permits) and rejects blank names or
   names starting with '-', which git would read as an option flag (option
   injection). Host-mode passes branch names as argv (not through `sh -c`),
   so shell metacharacters are already inert, but a leading-'-' name is still
   an argument-injection vector — hence the guard."
  [branch]
  (let [s (str branch)]
    (cond
      (str/blank? s)
      (result/shell-failure "Unsafe branch name: must not be blank" {:branch s})

      (str/starts-with? s "-")
      (result/shell-failure (str "Unsafe branch name: must not start with '-': " (pr-str s))
                            {:branch s})

      (not (re-matches #"[A-Za-z0-9._/-]+" s))
      (result/shell-failure (str "Unsafe branch name: " (pr-str s)) {:branch s})

      :else nil)))

(defn- ^{:stratum 0} gh-shell-opts
  "shell/run-bounded option map for a remote git or gh call, injecting the
   caller's `github-token` as GH_TOKEN, or GH_TOKEN and GITHUB_TOKEN
   blank for `push-auth/withheld` (`push-auth/host-token-env`), so
   host-mode uses the same credential the pipeline resolved — parity with
   sandbox's gh-exec-opts :env injection. GH_REPO is cleared with or
   without a token (`push-auth/cleared-repo-env`), so an ambient GH_REPO
   cannot point gh at another repository. `worktree-path` may be nil
   (e.g. `gh auth status` needs no cwd). With no token the call inherits
   the rest of the ambient environment. `extra-env` (the push fallback's
   `push-auth/retry-plan` env, or `push-auth/withheld-token-env`) is
   merged in last. A call
   carrying a token runs with git's tracing variables removed
   (`shell/trace-env-var?`), so a trace cannot log the credential. An
   :extra-env bound in `babashka.process/*defaults*` adds nothing
   (:ignore-defaults-env?)."
  ([worktree-path github-token] (gh-shell-opts worktree-path github-token nil))
  ([worktree-path github-token extra-env]
   (cond-> {:extra-env (merge push-auth/cleared-repo-env (push-auth/host-token-env github-token) extra-env)
            :ignore-defaults-env? true}
     worktree-path                           (assoc :dir (str worktree-path))
     (push-auth/carried-token github-token) (assoc :no-trace? true))))

(defn- ^{:stratum 0} fetch-token
  "The token argument a fetch of origin passes to `gh-shell-opts` for the
   release's GITHUB-TOKEN: `push-auth/withheld` when the release withheld
   its token, so the fetch runs with GH_TOKEN and GITHUB_TOKEN blank, else
   nil: a fetch carries no token of the release's own."
  [github-token]
  (when (= push-auth/withheld github-token) github-token))

(defn- ^{:stratum 0} repo-env
  "The env a gh command on REPOSITORY, `<host>/<owner>/<repo>`, adds to
   gh-shell-opts': GH_REPO naming it and GH_HOST its host, so neither a
   remote of the checkout nor an ambient setting picks another. nil for
   nil REPOSITORY, which leaves gh to pick it from the checkout."
  [repository]
  (when repository
    {"GH_REPO" repository "GH_HOST" (first (str/split repository #"/"))}))

(defn- ^{:stratum 0} branch-refspec
  "Full refspec pushing local `branch` to the same-named branch on the
   remote. Without an explicit destination, remote.origin.push can remap
   one release push (`<branch>` -> review/<branch>) but not another, so
   the PR branch could be left unchanged while the push succeeds."
  [branch]
  (str "refs/heads/" branch ":refs/heads/" branch))

(def ^{:stratum 0} pinned-object-args
  "Global git options under which git reads the object stored under an
   id, not a replacement, and a walk from it reaches only the parents its
   commits record: replace refs (`refs/replace/`), the commit-graph file
   (which also records each commit's root tree) and pack bitmaps off, and
   git's grafts-deprecation advice off, which git prints whenever it reads
   a graft file, /dev/null included. Used with `pinned-object-env` for the
   fix's push and the fix loop's object reads, so both see one set of
   objects. `cat-file` and `pack-objects` do not check stored content
   against its id."
  ["--no-replace-objects" "-c" "core.commitGraph=false" "-c" "pack.useBitmaps=false"
   "-c" "advice.graftFileDeprecated=false"])

(def ^{:stratum 0} pinned-object-env
  "The environment half of `pinned-object-args`: GIT_GRAFT_FILE=/dev/null,
   so `.git/info/grafts` gives no commit another parent."
  {"GIT_GRAFT_FILE" "/dev/null"})

(def ^{:stratum 0} store-args
  "Global git options for a push that reads objects only from the store
   `store-env` names: no lazy fetch of a missing object from a promisor
   remote, in git and in the processes it starts. A git that does not
   know the option refuses to run."
  ["--no-lazy-fetch"])

(defn- ^{:stratum 0} store-env
  "The environment under which git, and every process it starts, reads
   and writes objects only in `store`'s :objects directory
   (GIT_OBJECT_DIRECTORY) and, when :shallow names a file, treats the
   commits it lists as having no parents (GIT_SHALLOW_FILE), in place of
   the repository's own shallow file. Git then reads the alternates
   :objects' own info/alternates lists, and none from this process:
   `shell/run-bounded` drops the GIT_ALTERNATE_OBJECT_DIRECTORIES it
   inherits. Git clears both variables for a git it runs on a local
   remote."
  [{:keys [objects shallow]}]
  (cond-> {"GIT_OBJECT_DIRECTORY" (str objects)}
    shallow (assoc "GIT_SHALLOW_FILE" (str shallow))))

(defn- ^{:stratum 0} commit-refspec
  "Refspec pushing commit `sha` to the remote branch `branch`. Git
   matches a push source against local ref names before it reads it as an
   object id, so a branch named exactly `sha` would be pushed instead;
   `^{commit}` matches no ref name."
  [sha branch]
  (str sha "^{commit}:refs/heads/" branch))

(defn- ^{:stratum 0} lease-arg
  "The push option that makes git refuse a push to the remote branch
   `branch` unless the remote reports it at commit `expected`."
  [branch expected]
  (str "--force-with-lease=refs/heads/" branch ":" expected))

(def ^{:stratum 0} full-commit-id
  "A full commit id as git prints it: 40 lowercase hex digits (SHA-1) or
   64 (SHA-256)."
  #"[0-9a-f]{40}|[0-9a-f]{64}")

(def ^{:stratum 0} config-list-timeout-ms
  "Deadline for `config-hooks-failure`'s listing of the repository's
   config, for `remote-branch-sha!`'s `git remote get-url` calls and for
   `look-up-head`'s calls, from config/release-executor/timeouts.edn. Each
   is local, but the config, or a file it includes, can be a FIFO no
   process writes, and git waits on it with no end."
  (get timeouts-config/timeouts :release-executor/config-list-timeout-ms))

;; Generic command runner
(defn ^{:stratum 0} exec!
  "Run a git command in the worktree directory. `args` is an argv vector
   (e.g. [\"git\" \"rev-parse\" \"HEAD\"]) passed straight to the process — NOT
   through `sh -c` — so shell metacharacters in any argument are inert and
   there is no command-injection surface even if an argument carries
   untrusted data. Returns {:success? bool :output string :error string}.
   An interrupt comes back as a failure with :interrupted? true and the
   thread's interrupt flag set, so the caller can stop; on a thread already
   interrupted nothing starts (`shell/shell-unless-interrupted`).
   For ad-hoc git commands (rev-parse, diff --name-only, add, amend)."
  [worktree-path args]
  (try
    (let [r (apply shell/shell-unless-interrupted
                   {:dir (str worktree-path) :out :string :err :string :continue true
                    :env (shell/local-git-env)}
                   args)]
      (if (zero? (:exit r))
        (result/shell-success {:output (str/trim (get r :out ""))})
        (result/shell-failure (str/trim (get r :err ""))
                              (merge {:output (str/trim (get r :out ""))} (shell/stop-data r)))))
    (catch InterruptedException e
      (.interrupt (Thread/currentThread))
      (result/shell-failure (.getMessage e) {:output "" :interrupted? true}))
    (catch Exception e
      (result/shell-failure (.getMessage e) {:output ""}))))

;; Git operations
(defn ^{:stratum 0} stage-files!
  "Stage files in git worktree using git add."
  [worktree-path file-paths]
  (try
    (let [git-args (if (= file-paths :all)
                     ["git" "add" "."]
                     (into ["git" "add"] (map str file-paths)))
          r (apply shell/shell-unless-interrupted
                   {:dir (str worktree-path)
                    :out :string
                    :err :string
                    :continue true
                    :env (shell/local-git-env)}
                   git-args)]
      (if (zero? (:exit r))
        (result/shell-success {:output (get r :out "")})
        (result/shell-failure (get r :err "") (merge {:output (get r :out "")} (shell/stop-data r)))))
    (catch Exception e
      (result/shell-failure (.getMessage e)))))

(defn ^{:stratum 0} diff-stats
  "Get line-level diff stats for staged changes.

   Returns {:additions N :deletions N :files N} or nil on error."
  [worktree-path]
  (try
    (let [r (shell/shell-unless-interrupted
             {:dir (str worktree-path) :out :string :err :string :continue true
              :env (shell/local-git-env)}
             "git" "diff" "--cached" "--numstat")]
      (when (zero? (:exit r))
        (let [lines (str/split-lines (str/trim (get r :out "")))
              parsed (keep (fn [line]
                             (when-let [[_ adds dels] (re-matches #"(\d+)\t(\d+)\t.*" line)]
                               {:additions (parse-long adds)
                                :deletions (parse-long dels)}))
                           lines)]
          {:additions (reduce + 0 (map :additions parsed))
           :deletions (reduce + 0 (map :deletions parsed))
           :files (count parsed)})))
    (catch Exception _ nil)))

(defn ^{:stratum 0} count-test-defs
  "Count deftest forms in staged changes.

   Returns {:added N :removed N} or nil on error."
  [worktree-path]
  (try
    (let [r (shell/shell-unless-interrupted
             {:dir (str worktree-path) :out :string :err :string :continue true
              :env (shell/local-git-env)}
             "git" "diff" "--cached" "-U0")]
      (when (zero? (:exit r))
        (let [diff-text (get r :out "")
              added   (count (re-seq #"(?m)^\+.*\(deftest " diff-text))
              removed (count (re-seq #"(?m)^-.*\(deftest " diff-text))]
          {:added added :removed removed})))
    (catch Exception _ nil)))

(defn ^{:stratum 0} commit-changes!
  "Commit staged changes with the given message.

   Secrets in `commit-message` are replaced with the redaction marker
   (components/redaction) before git records it: a commit is pushed and
   kept in history, so the message is written once, redacted.

   Returns {:success? bool :commit-sha string :error string}"
  [worktree-path commit-message]
  (try
    (let [opts     {:dir (str worktree-path) :out :string :err :string :continue true
                    :env (shell/local-git-env)}
          commit-r (shell/shell-unless-interrupted opts "git" "commit" "-m" (redaction/redact commit-message))]
      (if (zero? (:exit commit-r))
        (let [sha-r (shell/shell-unless-interrupted opts "git" "rev-parse" "HEAD")]
          (if (zero? (:exit sha-r))
            (result/shell-success {:commit-sha (str/trim (get sha-r :out ""))
                                   :output (get commit-r :out "")})
            ;; The commit itself succeeded, but resolving its sha didn't — do
            ;; NOT report shell-success with an empty/missing :commit-sha,
            ;; which would mislead callers that expect a real sha. Surface
            ;; the rev-parse failure instead.
            (result/shell-failure (get sha-r :err "") (merge {:commit-sha nil} (shell/stop-data sha-r)))))
        (result/shell-failure (get commit-r :err "") (merge {:commit-sha nil} (shell/stop-data commit-r)))))
    (catch Exception e
      (result/shell-failure (.getMessage e) {:commit-sha nil}))))

(defn- ^{:stratum 0} inside-worktree?
  "True when `file` resolves inside `worktree-path` after canonicalization
   (collapses `..`, symlinks, and redundant separators). Kept self-contained
   rather than reusing files/path-traversal-anomaly, which depends on this
   namespace (a git→files require would cycle)."
  [worktree-path ^java.io.File file]
  (try
    (let [root   (.getCanonicalPath (java.io.File. (str worktree-path)))
          target (.getCanonicalPath file)]
      (or (= target root)
          (str/starts-with? target (str root java.io.File/separator))))
    ;; getCanonicalPath can throw on invalid paths / IO errors. The check
    ;; runs before write-file!'s own try, so fail closed here (treat as
    ;; escaping) — write-file! then returns a shell-failure, never throws.
    (catch Exception _ false)))

;; PR creation helpers (mirrors sandbox.clj equivalents)
(defn- ^{:stratum 0} parse-pr-ref
  "Parse a gh PR URL output into {:pr-url :pr-number}, or nil when the output
   carries no /pull/<n> reference."
  [output]
  (let [url (str/trim (or output ""))]
    (when-let [match (re-find #"/pull/(\d+)" url)]
      {:pr-url url :pr-number (parse-long (second match))})))

(defn- ^{:stratum 0} pr-already-exists?
  "True when a gh error indicates a PR already exists for the current branch."
  [error]
  (boolean (some-> error str/lower-case (str/includes? "already exists"))))

(defn- ^{:stratum 0} reuse-branch!
  "Check out `branch-name`, which `git checkout -b` could not create, when it
   already exists and holds HEAD: a retried or resumed release of the same
   run, whose branch name is fixed, carries on with the branch it made.
   Fails when the branch is missing (the create failed for another reason)
   or does not contain HEAD (it holds other work), and with :interrupted?
   when an interrupt kept one of its git calls from starting."
  [dir-opts branch-name base-branch create-error]
  (let [exists-r (shell/shell-unless-interrupted dir-opts "git" "rev-parse" "--verify" "--quiet"
                                                 (str "refs/heads/" branch-name))
        exists?  (zero? (:exit exists-r))
        holds-r  (when exists?
                   (shell/shell-unless-interrupted dir-opts "git" "merge-base" "--is-ancestor" "HEAD" branch-name))
        holds?   (and exists? (zero? (:exit holds-r)))
        checkout (when holds? (shell/shell-unless-interrupted dir-opts "git" "checkout" branch-name))
        stopped  (first (filter :interrupted? [exists-r holds-r checkout]))]
    (cond
      stopped       (result/shell-failure (get stopped :err "") (merge {:branch nil} (shell/stop-data stopped)))
      (not exists?) (result/shell-failure (str "Failed to create branch: " create-error)
                                          {:branch nil})
      (not holds?)  (result/shell-failure (msg/t :branch/diverged {:branch branch-name})
                                          {:branch nil})
      (zero? (:exit checkout))
      (result/shell-success {:branch branch-name :base-branch base-branch :reused? true})
      :else (result/shell-failure (str "Failed to check out branch: " (get checkout :err ""))
                                  {:branch nil}))))

(defn- ^{:stratum 0} repository-hook-keys
  "The keys in `git config --list --show-scope --name-only -z` output
   `out` that set up a hook in the repository's own config: the local and
   worktree scopes, files they include counted, which a process that
   writes the repository can change, unlike the user's global or system
   config or the command line. A hook is defined (git 2.54 and later) by
   hook.<name>.command, its program, and hook.<name>.event, the events it
   runs on; hook.<name>.enabled can turn one back on, and the nameless
   hook.command and hook.event count too. core.hooksPath does not turn
   these off."
  [out]
  (let [repository-scopes #{"local" "worktree"}
        hook-key          #"(?s)hook\.(?:.*\.)?(?:command|event|enabled)"]
    (into []
          (comp (filter (comp repository-scopes first))
                (map second)
                (filter (partial re-matches hook-key)))
          (partition 2 (str/split (str out) #"\u0000")))))

(defn- ^{:stratum 0} validate-store
  "Nil when `store`'s :objects names a directory, else a shell-failure."
  [{:keys [objects]}]
  (when-not (and objects (fs/directory? (str objects)))
    (result/shell-failure (msg/t :push/no-object-dir {:dir (pr-str objects)}))))

(defn ^{:stratum 0} bounded-exec!
  "`exec!` under `timeout-ms` (`shell/run-bounded`), for a local git call
   that reads config, which a FIFO can hold with no end: a call past the
   deadline is killed and fails with :timed-out? and its anomaly. An
   interrupt kills it too and fails with :interrupted?, the thread's
   interrupt flag set. An :extra-env bound in `babashka.process/*defaults*`
   adds nothing (:ignore-defaults-env?), as for the commands it checks."
  [worktree-path args timeout-ms]
  (try
    (let [r   (shell/run-bounded args {:dir worktree-path :timeout-ms timeout-ms :ignore-defaults-env? true})
          out (str/trim (get r :out ""))]
      (if (zero? (:exit r))
        (result/shell-success {:output out})
        (result/shell-failure (str/trim (get r :err "")) (merge {:output out} (shell/stop-data r)))))
    (catch Exception e
      (result/shell-failure (.getMessage e) {:output ""}))))

(defn- ^{:stratum 0} origin-token-plan
  "`push-auth/retry-plan` for origin's push target as its config reads
   now, each read made with RUN, a fn of an argv returning an
   `exec!`-shaped result (`bounded-exec!` under `config-list-timeout-ms`
   at every call site). Each command that would carry GITHUB-TOKEN makes
   this check right before it runs, so an origin a hook repointed after
   `step-scope-github-token` gets no token. {:env <retry env>} when the
   token may go, else {:skip <message key>}: a read that fails or is
   stopped reads as no value, so the token does not go. After a read
   stopped at its deadline or interrupted, the rest are not run: they
   read the same config and would only wait out their deadlines too."
  [run github-token]
  (let [stopped? (volatile! false)
        lines    (fn [args]
                   (when-not @stopped?
                     (let [r (run args)]
                       (when (or (:timed-out? r) (:interrupted? r)) (vreset! stopped? true))
                       (when (result/succeeded? r)
                         (remove str/blank? (str/split-lines (:output r)))))))
        pushurls (lines ["git" "config" "--get-all" "remote.origin.pushurl"])]
    (push-auth/retry-plan
     {:configured  (or (seq pushurls)
                       (lines ["git" "config" "--get-all" "remote.origin.url"]))
      :effective   (lines ["git" "remote" "get-url" "--push" "--all" "origin"])
      :pushurl?    (boolean (seq pushurls))
      :config      (lines ["git" "config" "--list"])
      :env-config? (push-auth/inherited-env-config? (shell/parent-env))}
     github-token)))

(defn- ^{:stratum 0} open-pr-lookup
  "The gh command that finds the PR already open, `:pick`, which takes its
   URL from the output, and the messages for a PR it does not find. With a
   `head-branch`, named `head` to gh, that is the one from it in
   `repository` into `base` (`pr-lookup/open-argv`), else the current
   branch's."
  [{:keys [head-branch repository base]}]
  (if head-branch
    {:argv       (pr-lookup/open-argv head-branch base)
     :pick       (partial pr-lookup/open-url repository)
     :unresolved :pr/named-unresolved
     :none       :pr/named-not-listed}
    {:argv       ["gh" "pr" "view" "--json" "url" "--jq" ".url"]
     :pick       identity
     :unresolved :pr/reuse-unresolved
     :none       :pr/reuse-no-url}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} validate-commit-sha
  "Nil when `sha` is a full commit id (`full-commit-id`), else a
   shell-failure: an abbreviated id or a ref name could name another
   commit by the time the push runs."
  [sha]
  (when-not (re-matches full-commit-id (str sha))
    (result/shell-failure (msg/t :push/invalid-commit {:sha (pr-str sha)}))))

(defn ^{:stratum 1} check-gh-auth!
  "Check if gh CLI is available and authenticated on the host. The optional
   `github-token` is injected as GH_TOKEN so the check reflects the
   credential the pipeline will use to open the PR (not just ambient host
   auth); the 0-arity keeps the historical public-interface signature and
   inherits the ambient environment.

   With `host`, the check is of that host alone (`--hostname`); without
   one, of every host gh has a login for.

   Returns {:available? bool :authenticated? bool :user string :error string},
   plus :timed-out? or :interrupted?, and :anomaly, when `gh auth status`
   hit its deadline or was interrupted."
  ([] (check-gh-auth! nil))
  ([github-token] (check-gh-auth! github-token nil))
  ([github-token host]
   (try
    ;; fs/which, not the `which` binary: Windows has none, so shelling out
    ;; to it reported gh missing on every Windows host.
     (if-not (fs/which "gh")
       (gh-unavailable "gh CLI not found. Install with: brew install gh")
       (let [auth-r (shell/run-bounded (cond-> ["gh" "auth" "status"] host (into ["--hostname" host]))
                                       (gh-shell-opts nil github-token))]
         (if (zero? (:exit auth-r))
           (let [output (get auth-r :out "")
                 user-match (re-find #"Logged in to [^\s]+ account (\S+)" output)]
             (gh-authenticated (or (second user-match) "unknown")))
          ;; A timeout or an interrupt is not an auth failure: report its own
          ;; message and carry its flag and :anomaly like the other bounded calls.
           (merge (gh-available-unauthenticated
                   (if (some auth-r [:timed-out? :interrupted?])
                     (get auth-r :err "")
                     (str "gh not authenticated. Run: gh auth login\n" (get auth-r :err ""))))
                  (shell/stop-data auth-r)))))
     (catch Exception e
       (gh-unavailable (.getMessage e))))))

(defn ^{:stratum 1} create-branch!
  "Create a new git branch for the release, branching from HEAD so that
   phase-boundary commits already on the task branch carry forward. When
   the branch already exists and contains HEAD, it is checked out instead
   (see reuse-branch!), never renamed: a renamed branch would get a second
   PR.

   Arguments:
   - worktree-path - Path to git worktree root
   - branch-name   - Name for the new branch
   - github-token  - optional: the release's token argument (`fetch-token`)

   Returns {:success? bool :branch string :base-branch string :error string}"
  [worktree-path branch-name & [github-token]]
  (or
   (validate-safe-branch-name branch-name)
   (try
     (let [dir-opts {:dir (str worktree-path) :out :string :err :string :continue true
                     :env (shell/local-git-env)}
           default-branch-r (shell/shell-unless-interrupted dir-opts
                                                            "git" "symbolic-ref" "refs/remotes/origin/HEAD")
           default-branch (if (zero? (:exit default-branch-r))
                            (-> (get default-branch-r :out "")
                                str/trim
                                (str/replace #"refs/remotes/origin/" ""))
                            "main")
          ;; Refresh origin/<default> before branching so later
          ;; origin/<base>...HEAD range diffs / commits-ahead resolve
          ;; against current tips (sandbox/create-branch! fetches too).
          ;; Best-effort: a fetch failure (offline worktree) degrades to a
          ;; possibly-stale base rather than aborting the release.
           fetch-r (shell/run-bounded ["git" "fetch" "origin" default-branch]
                                      (gh-shell-opts worktree-path (fetch-token github-token)))
          ;; An interrupt does not degrade: a checkout started on the
          ;; interrupted thread would run on unwatched.
           checkout-r (when-not (:interrupted? fetch-r)
                        (shell/shell-unless-interrupted dir-opts "git" "checkout" "-b" branch-name))]
       (cond
         (:interrupted? fetch-r)   (result/shell-failure (get fetch-r :err "") (merge {:branch nil} (shell/stop-data fetch-r)))
         (zero? (:exit checkout-r)) (result/shell-success {:branch branch-name :base-branch default-branch})
         :else                      (reuse-branch! dir-opts branch-name default-branch (get checkout-r :err ""))))
     (catch Exception e
       (result/shell-failure (.getMessage e) {:branch nil})))))

(defn ^{:stratum 1} fetch-branch!
  "Fetch origin/<branch> into the local worktree.

   Used when a stacked-PR base is a parent task's branch: pulls it so later
   `origin/<base>` range diffs and commits-ahead resolve on the host.
   `github-token`, optional, is the release's token argument (`fetch-token`).
   Returns a shell-result."
  [worktree-path branch & [github-token]]
  (or
   (validate-safe-branch-name branch)
   (try
     (let [r (shell/run-bounded ["git" "fetch" "origin" (str branch)]
                                (gh-shell-opts worktree-path (fetch-token github-token)))]
       (if (zero? (:exit r))
         (result/shell-success {:output (get r :out "")})
         (result/shell-failure (get r :err "") (shell/stop-data r))))
     (catch Exception e
       (result/shell-failure (.getMessage e))))))

(defn ^{:stratum 1} commits-ahead-of-base
  "Count commits HEAD has added since branching from origin/<base>.
   Uses the three-dot merge-base form so concurrent movement of origin/<base>
   does not shrink the count to zero. Returns nil on git failure."
  [worktree-path base-branch]
  (when-not (validate-safe-branch-name base-branch)
    (try
      (let [r (shell/shell-unless-interrupted
               {:dir (str worktree-path) :out :string :err :string :continue true
                :env (shell/local-git-env)}
               "git" "rev-list" "--count" "--right-only"
               (str "origin/" base-branch "...HEAD"))]
        (when (zero? (:exit r))
          (try
            (Long/parseLong (str/trim (get r :out "0")))
            (catch NumberFormatException _ nil))))
      (catch Exception _ nil))))

(defn ^{:stratum 1} diff-stats-range
  "Get diff stats for the changes this branch introduced since branching from
   origin/<base> — `git diff origin/<base>...HEAD --numstat` with the
   three-dot form (merge-base diff). Mirrors sandbox/diff-stats-range."
  [worktree-path base-branch]
  (when-not (validate-safe-branch-name base-branch)
    (try
      (let [r (shell/shell-unless-interrupted
               {:dir (str worktree-path) :out :string :err :string :continue true
                :env (shell/local-git-env)}
               "git" "diff" (str "origin/" base-branch "...HEAD") "--numstat")]
        (when (zero? (:exit r))
          (let [lines (str/split-lines (str/trim (get r :out "")))
                parsed (keep (fn [line]
                               (when-let [[_ adds dels] (re-matches #"(\d+)\t(\d+)\t.*" line)]
                                 {:additions (parse-long adds)
                                  :deletions (parse-long dels)}))
                             lines)]
            {:additions (reduce + 0 (map :additions parsed))
             :deletions (reduce + 0 (map :deletions parsed))
             :files (count parsed)})))
      (catch Exception _ nil))))

(defn ^{:stratum 1} count-test-defs-range
  "Count deftest forms added/removed in origin/<base>...HEAD (merge-base diff).
   Mirrors sandbox/count-test-defs-range."
  [worktree-path base-branch]
  (when-not (validate-safe-branch-name base-branch)
    (try
      (let [r (shell/shell-unless-interrupted
               {:dir (str worktree-path) :out :string :err :string :continue true
                :env (shell/local-git-env)}
               "git" "diff" (str "origin/" base-branch "...HEAD") "-U0")]
        (when (zero? (:exit r))
          (let [diff-text (get r :out "")
                added   (count (re-seq #"(?m)^\+.*\(deftest " diff-text))
                removed (count (re-seq #"(?m)^-.*\(deftest " diff-text))]
            {:added added :removed removed})))
      (catch Exception _ nil))))

(defn- ^{:stratum 1} raw-push!
  "One `git <git-args> push <push-args>` (push-branch!: `-u
   --recurse-submodules=no origin <branch-refspec>`) with GH_TOKEN and
   `auth-env` (nil, the fallback's `push-auth/retry-plan` env, or
   `push-auth/withheld-token-env`) injected. Returns a shell-result."
  [worktree-path push-args github-token auth-env git-args]
  (try
    (let [r (shell/run-bounded (into ["git"] (concat git-args ["push"] push-args))
                               (gh-shell-opts worktree-path github-token auth-env))]
      (if (zero? (:exit r))
        (result/shell-success {:output (get r :out "")})
        ;; Stopped mid-push, it may have reached origin: :timed-out? or
        ;; :interrupted? marks the outcome unknown.
        (result/shell-failure (get r :err "") (shell/stop-data r))))
    ;; An exception with no message is named by its class.
    (catch Exception e
      (result/shell-failure (or (.getMessage e) (str e))))))

(defn- ^{:stratum 1} with-https-token-fallback!
  "Run `push!`, a fn of an extra env map (or nil) returning a
   shell-result, which carries `github-token`. Right before the push,
   origin's config is read and checked (`origin-token-plan`): the push
   keeps the token only when origin has one push URL, no rewrite rule
   matches it, it is on github.com, and the environment carries no git
   config of its own, and otherwise runs with
   `push-auth/withheld-token-env` as its env. On failure with a token
   present, the check runs again and, when it passes, the push is
   retried once over HTTPS with the token in that push's environment
   only, so an SSH `origin` that GH_TOKEN alone can't authenticate still
   pushes. Both pushes name origin, so the destination checked is the
   one used. Otherwise (mirrors, insteadOf rewrites, other hosts) the
   original failure comes back with the reason no credential was sent
   appended to :error and the message key in :token-retry-skipped.
   origin and .git/config are never modified. With no token, no check
   runs and the push runs once with the ambient environment.
   Shared by push-branch!, push-commit! and force-push!."
  [worktree-path github-token push!]
  (let [token  (push-auth/carried-token github-token)
        plan!  #(origin-token-plan (fn [args] (bounded-exec! worktree-path args config-list-timeout-ms))
                                   token)
        result (push! (when (and token (not (:env (plan!))))
                        push-auth/withheld-token-env))]
    ;; A push stopped at its deadline or interrupted may have reached
    ;; origin: retrying it would hide that unknown outcome behind the retry's.
    (if (or (result/succeeded? result) (not token)
            (:timed-out? result) (:interrupted? result))
      result
      (let [{:keys [env skip]} (plan!)]
        (if env
          (push! env)
          (assoc result
                 :error (str (:error result) "\n"
                             (msg/t :push/token-retry-skipped {:reason (msg/t skip)}))
                 :token-retry-skipped skip))))))

(defn- ^{:stratum 1} raw-force-push!
  "One `git push --force-with-lease --recurse-submodules=no origin
   <branch-refspec>` with GH_TOKEN and `auth-env` (nil, the fallback's
   `push-auth/retry-plan` env, or `push-auth/withheld-token-env`)
   injected. Names origin and the full refspec, as push-branch!'s
   raw-push! call does, so pushRemote/pushDefault and remote.origin.push
   cannot send it elsewhere. Returns a shell-result."
  [worktree-path branch-name github-token auth-env]
  (try
    (let [r (shell/run-bounded ["git" "push" "--force-with-lease" push-auth/no-submodules-arg "origin"
                                (branch-refspec branch-name)]
                               (gh-shell-opts worktree-path github-token auth-env))]
      (if (zero? (:exit r))
        (result/shell-success {:output (get r :out "")})
        (result/shell-failure (get r :err "") (shell/stop-data r))))
    (catch Exception e
      (result/shell-failure (.getMessage e)))))

(defn ^{:stratum 1} write-file!
  "Write content to a path inside the worktree, creating parent dirs.
   Rejects a `rel-path` that escapes the worktree root (absolute path, `..`
   segments, or symlinked parents) via a canonical-path check — parity with
   the sandbox backend's guard. Returns {:success? bool :output string
   :error string}."
  [worktree-path rel-path content]
  (let [file (java.io.File. (str worktree-path) (str rel-path))]
    (if-not (inside-worktree? worktree-path file)
      (result/shell-failure (str "Path traversal rejected: " rel-path
                                 " escapes worktree root"))
      (try
        (let [parent (.getParentFile file)]
          (when parent (.mkdirs parent))
          (spit file content)
          (result/shell-success {:output (str rel-path)}))
        (catch Exception e
          (result/shell-failure (.getMessage e)))))))

(defn- ^{:stratum 1} gh-edit-pr-body!
  "Run `gh pr edit <n> --body <body>` on the host against `repository`
   (`pr-lookup/pinned-argv`, `repo-env`), injecting `github-token` as GH_TOKEN.
   `body` is published as given; callers go through edit-pr-body!, which
   redacts it first.
   Returns {:success? bool :output string :error string}."
  [worktree-path pr-number body github-token repository]
  (try
    (let [r (shell/run-bounded (pr-lookup/pinned-argv ["gh" "pr" "edit" (str pr-number) "--body" (or body "")] repository)
                               (gh-shell-opts worktree-path github-token (repo-env repository)))]
      (if (zero? (:exit r))
        (result/shell-success {:output (get r :out "")})
        (result/shell-failure (get r :err "") (shell/stop-data r))))
    (catch Exception e
      (result/shell-failure (.getMessage e)))))

(defn ^{:stratum 1} pr-base!
  "The base branch of the PR at `pr-url`, via `gh pr view` on the host
   against `repository` (`pr-lookup/pinned-argv`, `repo-env`), with `github-token`
   as GH_TOKEN: {:success? true :base name}, or a failure carrying gh's
   error."
  [worktree-path pr-url github-token repository]
  (try
    (let [r (shell/run-bounded (pr-lookup/pinned-argv (pr-lookup/base-argv pr-url) repository)
                               (gh-shell-opts worktree-path github-token (repo-env repository)))]
      (if (zero? (:exit r))
        (result/shell-success {:base (str/trim (get r :out ""))})
        (result/shell-failure (get r :err "") (shell/stop-data r))))
    (catch Exception e
      (result/shell-failure (.getMessage e)))))

(defn- ^{:stratum 1} look-up-head
  "pr-lookup/head-from-lookups for `head-branch`, else for the branch
   checked out in `worktree-path`. Each git call reads config, so it runs
   under `config-list-timeout-ms` (`bounded-exec!`)."
  [worktree-path head-branch]
  (let [look-up #(bounded-exec! worktree-path % config-list-timeout-ms)]
    (pr-lookup/head-from-lookups (if head-branch
                                   (result/shell-success {:output head-branch})
                                   (look-up pr-lookup/branch-argv))
                                 (look-up pr-lookup/push-url-argv))))

(defn- ^{:stratum 1} reuse-existing-pr!
  "Resolve the PR already open (`open-pr-lookup` of `named`), so a release
   retry reuses it instead of opening a duplicate. gh runs against
   `named`'s :pr-repository (`pr-lookup/pinned-argv`, `repo-env`).
   Falls back to a failure carrying that lookup's error (not the original
   create error) when it does not find the PR — so retries are
   debuggable."
  [worktree-path named github-token]
  (try
    (let [{:keys [argv pick unresolved none]} (open-pr-lookup named)
          repository (:pr-repository named)
          r   (shell/run-bounded (pr-lookup/pinned-argv argv repository)
                                 (gh-shell-opts worktree-path github-token (repo-env repository)))
          out (pick (get r :out ""))]
      (if-let [pr (and (zero? (:exit r)) (parse-pr-ref (str out)))]
        (result/shell-success pr)
        (result/shell-failure (msg/t unresolved
                                     (assoc named :error (or (not-empty (str/trim (get r :err "")))
                                                             (not-empty (str/trim (str out)))
                                                             (msg/t none named))))
                              (merge {:pr-url nil :pr-number nil} (shell/stop-data r)))))
    (catch Exception e
      (result/shell-failure (.getMessage e) {:pr-url nil :pr-number nil}))))

(defn ^{:stratum 1} config-hooks-failure
  "Nil when the repository's own config sets no hook key
   (`repository-hook-keys`), else a shell-failure naming the keys, which
   it also holds as :config/hook-keys. A failure too when
   `git <git-args> config --list` fails, cannot start,
   runs past `config-list-timeout-ms` (`shell/run-bounded` then kills it)
   or is interrupted, so a hook cannot be ruled out. An interrupt kills
   the listing's git (`shell/run-bounded`), which leaves the thread's
   interrupt flag set. No failure carries :timed-out? or :interrupted?: on a
   push result those keys say the push may have reached origin, and this
   refusal comes before any push. A hook the config defines can run
   whatever core.hooksPath says, during a push as well
   (reference-transaction, when the push updates the remote-tracking ref).
   The listing reads the config the push does: an :extra-env bound in
   `babashka.process/*defaults*` adds nothing to either
   (:ignore-defaults-env?). With LIMIT-MS the listing runs at most that
   long, if it is less."
  ([worktree-path git-args] (config-hooks-failure worktree-path git-args nil))
  ([worktree-path git-args limit-ms]
   (let [argv (into ["git"] (concat git-args ["config" "--list" "--show-scope" "--name-only" "-z"]))
         timeout-ms (cond-> config-list-timeout-ms limit-ms (min (max 1 limit-ms)))]
     (try
       (let [listed (shell/run-bounded argv {:dir worktree-path :timeout-ms timeout-ms
                                             :ignore-defaults-env? true})
             found  (repository-hook-keys (:out listed))]
         (cond
           (:timed-out? listed)
           (result/shell-failure (msg/t :push/config-timed-out {:timeout-ms timeout-ms}))

           (:interrupted? listed)
           (result/shell-failure (msg/t :push/config-interrupted))

           (not= 0 (:exit listed))
           (result/shell-failure (msg/t :push/config-unreadable {:error (str/trim (str (:err listed)))}))

           (seq found)
           (result/shell-failure (msg/t :push/config-hooks {:keys (str/join ", " found)})
                                 {:config/hook-keys found})))
       (catch Exception e
         (result/shell-failure (msg/t :push/config-unreadable {:error (or (.getMessage e) (str e))})))))))

(defn- ^{:stratum 1} ls-remote-branch-sha!
  "The commit origin's `branch` points at, from `git <git-args> ls-remote`
   on the host (`dag/ls-remote-sha`), or a failure. It carries
   `github-token` only when origin passes the check made right before it
   (`origin-token-plan`), and otherwise runs with
   `push-auth/withheld-token-env`."
  [worktree-path branch github-token git-args]
  (try
    (let [token  (push-auth/carried-token github-token)
          carry? (and token
                      (:env (origin-token-plan
                             (fn [args] (bounded-exec! worktree-path args config-list-timeout-ms))
                             token)))
          argv   (into ["git"] (concat git-args ["ls-remote" "origin" (str "refs/heads/" branch)]))
          r      (shell/run-bounded argv (gh-shell-opts worktree-path github-token
                                                        (when (and token (not carry?))
                                                          push-auth/withheld-token-env)))]
      (if (zero? (:exit r))
        (result/shell-success {:sha (dag/ls-remote-sha (get r :out "") branch)})
        (result/shell-failure (get r :err "") (shell/stop-data r))))
    (catch Exception e
      (result/shell-failure (.getMessage e)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} find-pr!
  "Look up the PR `branch` already has into `base`, in any state, via gh
   on the host in `repository`, `<host>/<owner>/<repo>` (see pr-lookup, `pr-lookup/pinned-argv`,
   `repo-env`). Only a PR from the repository origin pushes to counts
   (`look-up-head`): another fork's PR from a branch of the same name is
   not this release's. Returns {:success? true :pr pr-or-nil}, or a failure
   carrying gh's error. An interrupted or timed-out lookup of the head is
   the failure, and gh does not run."
  [worktree-path branch base github-token repository]
  (or
   (validate-safe-branch-name branch)
   (let [{:keys [stopped] head-repository :repository} (look-up-head worktree-path branch)]
     (or
      stopped
      (try
        (let [r (shell/run-bounded (pr-lookup/pinned-argv (pr-lookup/lookup-argv branch base) repository)
                                   (gh-shell-opts worktree-path github-token (repo-env repository)))]
          (if (zero? (:exit r))
            (result/shell-success {:pr (pr-lookup/parse-lookup head-repository (get r :out ""))})
            (result/shell-failure (get r :err "") (shell/stop-data r))))
        (catch Exception e
          (result/shell-failure (.getMessage e))))))))

(defn ^{:stratum 2} remote-branch-sha!
  "The commit origin's `branch` points at, via `git <git-args> ls-remote`
   on the host: {:success? true :sha sha-or-nil} (nil: no such branch),
   or a failure when the remote did not answer. Only the exact ref is read
   (`dag/ls-remote-sha`). The two `git remote get-url` calls that check where
   the push goes run under `config-list-timeout-ms` (`bounded-exec!`); the
   first one that times out or is interrupted is the result, and the
   second does not run after the first stopped. An interrupt fails the
   call with :interrupted? and the thread's interrupt flag set."
  [worktree-path branch github-token & [git-args]]
  (or
   (validate-safe-branch-name branch)
   (let [get-url  #(bounded-exec! worktree-path (into ["git" "remote" "get-url"] %) config-list-timeout-ms)
         stopped? #(or (:timed-out? %) (:interrupted? %))
         fetch    (get-url ["origin"])
         ;; Both calls read the same config: after a stop the second would
         ;; only wait out its deadline too.
         pushes   (when-not (stopped? fetch) (get-url ["--push" "--all" "origin"]))
         stopped  (first (filter stopped? [fetch pushes]))]
     ;; ls-remote asks origin's fetch URL; it speaks for the push only when
     ;; the push goes there and nowhere else.
     (cond
       stopped
       stopped

       (not (and (result/succeeded? fetch) (result/succeeded? pushes)
                 (= [(:output fetch)] (remove str/blank? (str/split-lines (:output pushes))))))
       (result/shell-failure (msg/t :push/probe-destination-differs))

       :else
       (ls-remote-branch-sha! worktree-path branch github-token git-args)))))

(defn ^{:stratum 2} edit-pr-body!
  "Update the body of an existing PR using gh CLI on the host. Secrets in
   `body` are replaced with the redaction marker (components/redaction)
   first: the body is LLM-written and the PR may be public. Injects
   `github-token` as GH_TOKEN, and runs against `repository`.
   Returns {:success? bool :output string :error string}."
  [worktree-path pr-number body github-token repository]
  (gh-edit-pr-body! worktree-path pr-number (redaction/redact body) github-token repository))

(defn ^{:stratum 2} push-branch!
  "Push the current branch to origin. Injects `github-token` as GH_TOKEN for
   gh's git credential helper when origin passes the check made right
   before the push (`with-https-token-fallback!`). If the push fails and
   a token is present, retries over HTTPS with the token passed in that
   push's environment only (see `push-auth/retry-plan`) — so a
   token-only environment whose `origin` is a github.com SSH remote can
   still push. Mirrors, rewritten URLs and other hosts get no token and
   are not retried.

   The optional `github-token` drives GH_TOKEN injection and the HTTPS
   fallback; the 2-arity keeps the historical public-interface signature
   (ambient credentials, no fallback).

   Returns {:success? bool :error string}"
  ([worktree-path branch-name] (push-branch! worktree-path branch-name nil))
  ([worktree-path branch-name github-token]
   (or
    (validate-safe-branch-name branch-name)
    (with-https-token-fallback!
      worktree-path github-token
      #(raw-push! worktree-path ["-u" push-auth/no-submodules-arg "origin" (branch-refspec branch-name)]
                  github-token % nil)))))

(defn ^{:stratum 2} push-commit!
  "Push commit `sha` to origin's branch `branch-name` (`git <git-args>
   <pinned-object-args> <store-args> push --no-verify --no-signed
   --no-follow-tags --recurse-submodules=no
   --force-with-lease=refs/heads/<branch>:<expected> origin
   <sha>^{commit}:refs/heads/<branch>`, with `pinned-object-env` and
   `store-env`): the remote gets that commit and the history its objects
   name, whatever a local ref names by then. `store` is {:objects
   :shallow}. Git reads objects only from the :objects directory, and a
   push that needs one it lacks fails: nothing is read from the
   repository's own store unless :objects is that store. Refused when
   :objects is not a directory. No replace ref, graft, commit-graph file
   or pack bitmap can turn the id into another object or add objects the
   commit does not reach. No tag is sent, even with push.followTags set:
   a tag the gates did not read, its annotation included. Submodule
   recursion is off, so push.recurseSubmodules=only cannot skip this push
   and still succeed. Refused while the repository's own config sets a
   hook key, or when git cannot list that config: the listing fails,
   takes over `config-list-timeout-ms` or is interrupted
   (`config-hooks-failure`). A hook the config defines can run whatever
   core.hooksPath says.
   `--no-verify` keeps a pre-push hook from running even when `git-args`
   leave the hooks directory on; it also skips a pre-push hook the user's
   global or system config defines.
   `--no-signed` keeps push.gpgSign from running the signing program.
   The push carries a lease on `expected` (`lease-arg`): git refuses it
   (\"stale info\") unless origin reports the branch at that commit, so a
   branch moved or deleted meanwhile is refused; a branch already at
   `sha` is reported up to date and left alone. At `expected` the lease
   turns off git's own fast-forward checks: git replaces the branch even
   when `sha` does not descend from `expected`, or when the store lacks
   `expected` (a plain push's \"fetch first\"). The caller pushes only a
   commit whose one parent is `expected`, or its rebase. Git reads parents only down to
   the commits :shallow lists. `sha` and `expected` must be full commit
   ids. Token handling as push-branch!.
   Returns {:success? bool :error string}"
  [worktree-path sha branch-name github-token git-args store expected]
  (let [push-git-args (into (vec git-args) (concat pinned-object-args store-args))]
    (or
     (validate-safe-branch-name branch-name)
     (validate-commit-sha sha)
     (validate-commit-sha expected)
     (validate-store store)
     (config-hooks-failure worktree-path push-git-args)
     (with-https-token-fallback!
       worktree-path github-token
       #(raw-push! worktree-path ["--no-verify" "--no-signed" "--no-follow-tags"
                                  push-auth/no-submodules-arg (lease-arg branch-name expected)
                                  "origin" (commit-refspec sha branch-name)]
                   github-token (merge % pinned-object-env (store-env store)) push-git-args)))))

(defn ^{:stratum 2} force-push!
  "Force-push the current branch with --force-with-lease, injecting
   `github-token` as GH_TOKEN so gh's git credential helper authenticates
   with the pipeline credential (the PR-doc amend path uses this). If the push
   fails and a token is present, retries over HTTPS + token auth via the same
   with-https-token-fallback! that push-branch! uses — an SSH `origin` can't be
   authenticated by GH_TOKEN alone, so without this the PR-doc amend push would
   fail in a token-only local run. `branch-name` is the release branch
   push-branch! pushed; both push the same full refspec. Returns a
   shell-result."
  [worktree-path branch-name github-token]
  (or
   (validate-safe-branch-name branch-name)
   (with-https-token-fallback!
     worktree-path github-token
     #(raw-force-push! worktree-path branch-name github-token %))))

(defn ^{:stratum 2} create-pr!
  "Create a pull request using gh CLI on the host.

   Two robustness guarantees matching sandbox/create-pr!:
   - A `gh pr create` that exits 0 but prints no PR URL is a FAILURE — release
     must never claim a PR it never opened.
   - A branch that already has an open PR (retry/resume) reuses that PR
     (`reuse-existing-pr!`) rather than opening a duplicate.

   The head is `:head-branch`, or the branch checked out, named as origin's
   (`pr-lookup/head-ref`) and passed as `--head`: gh's own head detection
   can miss a pushed branch when the checkout has a second remote for the
   same repository. A detached HEAD leaves the head to gh. An interrupted
   or timed-out lookup, or an unsafe branch name, returns a failure without
   running gh.

   The optional `github-token` (injected as GH_TOKEN) is the new host-mode
   credential path; the 2-arity keeps the historical public-interface
   signature and inherits the ambient environment.

   With a :repository in `pr-opts`, `<host>/<owner>/<repo>`, gh opens and
   looks up the PR there (`pr-lookup/pinned-argv`, `repo-env`); the release
   pipeline passes origin's. With none, gh picks it from the checkout.

   Secrets in the title and body are replaced with the redaction marker
   (components/redaction) before gh runs.

   Returns {:success? bool :pr-number int :pr-url string :error string}"
  ([worktree-path pr-opts] (create-pr! worktree-path pr-opts nil))
  ([worktree-path {:keys [title body base-branch head-branch repository]} github-token]
   (let [base  (or base-branch "main")
         ;; Title and body are LLM-written and may quote a credential the
         ;; agent saw; a PR is public, so strip secrets before gh sees them.
         title (redaction/redact title)
         body  (redaction/redact body)]
     (or
      (validate-safe-branch-name base)
      (some-> head-branch validate-safe-branch-name)
      (let [{:keys [stopped branch head] head-repository :repository} (look-up-head worktree-path head-branch)]
        (or
         stopped
         (some-> branch validate-safe-branch-name)
         (try
           (let [result (shell/run-bounded (pr-lookup/pinned-argv (pr-lookup/create-argv title body base head) repository)
                                           (gh-shell-opts worktree-path github-token (repo-env repository)))]
             (cond
               (zero? (:exit result))
               (if-let [pr (parse-pr-ref (get result :out ""))]
                 (result/shell-success pr)
                 (result/shell-failure (msg/t :pr/create-unconfirmed
                                              {:output (str/trim (get result :out ""))})
                                       {:pr-url nil :pr-number nil}))

               (pr-already-exists? (get result :err ""))
               ;; A pinned release, or a branch gh pr view would read as a PR
               ;; number, is looked up by its branch, its head repository and
               ;; its base, so a stacked release does not reuse a PR into
               ;; another base.
               (reuse-existing-pr! worktree-path
                                   {:head-branch (or head-branch
                                                     (when (or repository (re-matches #"\d+" (str branch))) branch))
                                    :head head :repository head-repository :base base
                                    :pr-repository repository}
                                   github-token)

               ;; Interrupted mid-create, the PR may exist: :interrupted?
               ;; marks the outcome unknown.
               :else
               (result/shell-failure (get result :err "")
                                     (merge {:pr-url nil :pr-number nil} (shell/stop-data result)))))
           (catch Exception e
             (result/shell-failure (.getMessage e) {:pr-url nil :pr-number nil})))))))))
