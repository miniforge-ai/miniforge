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
(ns ai.miniforge.release-executor.sandbox.commands
  "The single sandbox commands `sandbox` builds its operations from:
   `exec!`, the container path and branch-name guards, gh and git output
   parsing, and the operations that run one git or gh command (or a fixed
   short sequence of them). Split out of `sandbox` (rule 210); `sandbox`
   keeps aliases for the names its callers use.

   All commands are governed — they execute inside the task capsule via
   dag/executor-execute!, never through host-side shell/sh."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [ai.miniforge.redaction.interface :as redaction]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} unsafe-container-path-result
  [message type path]
  (result/shell-failure message {:type type :path path}))

(defn ^{:stratum 0} exec!
  "Execute a command in the sandbox environment.
   Returns {:success? bool :output string :error string}, plus
   :timed-out? true when the runtime stopped the command at its deadline
   (exit 124, coreutils timeout(1)'s convention), or :interrupted? true
   when it was interrupted (exit 130, or the executor's :exec-interrupted):
   either way it may have taken effect. A Kubernetes pod lookup the
   deadline or an interrupt stopped (:pod-timeout, :pod-interrupted) is
   marked the same way.
   Optional opts map is merged with {:capture-output? true} and
   forwarded to the executor (supports :env, :timeout-ms, :workdir)."
  ([executor env-id command] (exec! executor env-id command {}))
  ([executor env-id command opts]
   (let [r (dag/executor-execute! executor env-id command
                                  (merge {:capture-output? true} opts))]
     (if (dag/ok? r)
       (let [{:keys [exit-code stdout stderr]} (:data r)]
         (if (zero? exit-code)
           (result/shell-success {:output (str/trim (or stdout ""))})
           (result/shell-failure (str/trim (or stderr ""))
                                 (cond-> {:output (str/trim (or stdout ""))}
                                   (= 124 exit-code) (assoc :timed-out? true)
                                   (= 130 exit-code) (assoc :interrupted? true)))))
       (let [code (get-in r [:error :code])]
         (result/shell-failure (str "Executor error: " (:error r))
                               (cond-> {:output ""}
                                 (= :pod-timeout code)                       (assoc :timed-out? true)
                                 (#{:exec-interrupted :pod-interrupted} code) (assoc :interrupted? true))))))))

(defn ^{:stratum 0} token-auth-env
  "Environment for one push that authenticates to GitHub with `token`, or
   nil when `remote-url` is not a github.com SSH (git@github.com:path) or
   HTTPS URL (any host case, default port allowed, as #2125's host-mode
   retry reads it). Untrusted code can repoint the capsule's origin, and
   GH_TOKEN is a GitHub credential, so no other host gets it.

   The settings travel as GIT_CONFIG_COUNT / GIT_CONFIG_KEY_n /
   GIT_CONFIG_VALUE_n (git 2.31+), so the token is never written to the
   capsule's .git/config:
   url.https://github.com/.insteadOf sends an SSH origin over HTTPS for
   this command only, and after an empty http.https://github.com/.extraHeader
   drops headers from other config, the token goes as Basic
   x-access-token:<token>."
  [remote-url token]
  (let [url      (str remote-url)
        ssh-host (second (re-matches #"git@([^:/]+):.+" url))
        ;; Locale/ROOT: under tr-TR the default locale folds I to dotless ı.
        host     (some-> (or ssh-host
                             (second (re-matches #"(?i)https://(?:[^@/]*@)?([^:/]+)(?::443)?/.+" url)))
                         (.toLowerCase java.util.Locale/ROOT))]
    (when (= "github.com" host)
      (let [base    (str "https://" host "/")
            header  (str "Authorization: Basic "
                         (.encodeToString (java.util.Base64/getEncoder)
                                          (.getBytes (str "x-access-token:" token) "UTF-8")))
            entries (cond-> [[(str "http." base ".extraHeader") ""]
                             [(str "http." base ".extraHeader") header]]
                      ssh-host (conj [(str "url." base ".insteadOf") (str "git@" ssh-host ":")]))]
        (reduce-kv (fn [env i [k v]]
                     (assoc env (str "GIT_CONFIG_KEY_" i) k (str "GIT_CONFIG_VALUE_" i) v))
                   {"GIT_CONFIG_COUNT" (str (count entries))}
                   entries)))))

(defn ^{:stratum 0} parse-pr-ref
  "Parse a gh PR URL into {:pr-url :pr-number}, or nil when the output carries
   no /pull/<n> reference (so a phantom success can be told from a real PR)."
  [output]
  (let [url (str/trim (or output ""))]
    (when-let [match (re-find #"/pull/(\d+)" url)]
      {:pr-url url :pr-number (parse-long (second match))})))

(defn ^{:stratum 0} pr-already-exists?
  "True when a gh error indicates a PR already exists for the current branch."
  [error]
  (boolean (some-> error str/lower-case (str/includes? "already exists"))))

;; Diff inspection (governed equivalents of git/diff-stats, git/count-test-defs)
(defn ^{:stratum 0} numstat-totals
  "Parse `git diff <range> --numstat` output into {:additions :deletions :files}."
  [output]
  (let [lines (remove str/blank? (str/split-lines (str/trim (or output ""))))
        parsed (keep (fn [line]
                       (when-let [[_ adds dels] (re-matches #"(\d+)\t(\d+)\t.*" line)]
                         {:additions (parse-long adds)
                          :deletions (parse-long dels)}))
                     lines)]
    {:additions (reduce + 0 (map :additions parsed))
     :deletions (reduce + 0 (map :deletions parsed))
     :files (count parsed)}))

(defn ^{:stratum 0} count-deftest
  "Count `(deftest …` lines added vs removed in a unified diff body."
  [diff-text]
  {:added   (count (re-seq #"(?m)^\+.*\(deftest " (or diff-text "")))
   :removed (count (re-seq #"(?m)^-.*\(deftest " (or diff-text "")))})

(defn ^{:stratum 0} config-read-opts
  "EXEC-OPTS for a git read of the sandbox's config: without its :env or
   :git-credentials?, so it runs without the token or the executor's git
   credentials, and stopped at the deadline for a config
   listing, or at a shorter :timeout-ms the caller sets, since config can
   be a FIFO that holds the read with no end."
  [exec-opts]
  (let [limit (get timeouts-config/timeouts :release-executor/config-list-timeout-ms)]
    (-> (dissoc exec-opts :env :git-credentials?)
        (update :timeout-ms #(if (and % (pos? %)) (min % limit) limit)))))

(defn ^{:stratum 0} origin-target-failure
  "Nil when the sandbox's git config gives origin a configured URL, sets
   no remote group named origin, and no URL a push to origin goes to
   holds a `%`, else `push-auth/origin-refusal`: the reads of
   `push-auth/push-target-refusal`, each made with READ, a
   `config-reader`, so a read that fails or is stopped refuses too. Run
   before each command that pushes to origin or reads origin's branch for
   the push, on any executor, the worktree executor's included."
  [read]
  (some-> (push-auth/push-target-refusal read) push-auth/origin-refusal))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} config-reader
  "One reader of the sandbox's git config for the check before one
   command: a fn of an argv that runs it with `config-read-opts` and gives
   each argv's first result again when asked again, so the refusal and
   the reads after it judge the same reads. They judge the config as it
   stood when it was read."
  [executor env-id exec-opts]
  (let [opts (config-read-opts exec-opts)]
    (memoize (fn [argv] (exec! executor env-id argv opts)))))

(defn ^{:stratum 1} validate-safe-container-path
  "Return nil when `path` is safe to interpolate into a single-quoted shell argument
   and cannot escape the container working directory.

   Two classes of attack are blocked:

   1. Path traversal -- any `..` segment (lexical check; host-side
      normalization cannot be applied to a container path).

   2. Shell injection -- any character that terminates a POSIX single-quoted
      string or introduces a shell metacharacter that survives quoting:
      single-quote, backslash, backtick, $, !, space, tab, newline, NUL,
      and the glob/redirect set (; | & > < ( ) { } * ? [ ] # ~).

   Returns a shell failure result with `:type :path-traversal` or
   `:type :shell-injection` on violation."
  [path]
  (let [s (str path)]
    (cond
      (or (str/starts-with? s "/")
          (re-find #"^[A-Za-z]:" s))
      (unsafe-container-path-result
       "Path traversal rejected: sandbox path must be relative"
       :path-traversal
       s)

      (re-find #"(^|[/\\])\.\.([/\\]|$)" s)
      (unsafe-container-path-result
       "Path traversal rejected: sandbox path contains .. segment"
       :path-traversal
       s)

      (re-find #"['\\`$! \t\n\r\x00;|&><(){}*?\[\]#~]" s)
      (unsafe-container-path-result
       "Shell injection rejected: sandbox path contains unsafe character"
       :shell-injection
       s))))

(defn ^{:stratum 1} validate-safe-branch-name
  "Return nil when `branch` is safe to interpolate unquoted into a shell
   command (git checkout -b, git push, --base). Allows only
   [a-zA-Z0-9._/-] — the character set git itself permits for branch names.
   Additionally rejects blank names and names starting with '-', which
   would be interpreted by git as option flags (option injection)."
  [branch]
  (let [s (str branch)]
    (cond
      (str/blank? s)
      (unsafe-container-path-result
       "Shell injection rejected: branch name must not be blank"
       :shell-injection
       s)

      (str/starts-with? s "-")
      (unsafe-container-path-result
       "Shell injection rejected: branch name must not start with '-'"
       :shell-injection
       s)

      (re-find #"[^a-zA-Z0-9._/\-]" s)
      (unsafe-container-path-result
       "Shell injection rejected: branch name contains unsafe character"
       :shell-injection
       s))))

;; Git / GH operations (mirrors git.clj)
(defn ^{:stratum 1} check-gh-auth!
  "Check if gh CLI is available and authenticated inside the container.
   Optional opts supports :env for injecting GH_TOKEN. With `host`, a
   name `push-auth/url-host` gave, the check is of that host alone
   (`--hostname`)."
  ([executor env-id] (check-gh-auth! executor env-id {}))
  ([executor env-id opts] (check-gh-auth! executor env-id opts nil))
  ([executor env-id opts host]
   (let [r (exec! executor env-id (cond-> "gh auth status" host (str " --hostname " host)) opts)]
     (if (result/succeeded? r)
       {:available? true :authenticated? true :user "container-token"}
       {:available? true :authenticated? false :error (:error r)}))))

(defn ^{:stratum 1} detect-default-branch
  "Detect the default branch from the remote. Falls back to
   \"refs/remotes/origin/main\" when :output is blank, not merely absent —
   exec!'s executor-error branch always includes :output (as \"\"), so
   (:output r default) alone would never reach the default in that case,
   quietly producing an empty branch name downstream instead of masking
   nothing."
  [executor env-id]
  (let [r (exec! executor env-id
                 "git symbolic-ref refs/remotes/origin/HEAD 2>/dev/null || echo refs/remotes/origin/main")
        out (:output r)]
    (-> (if (str/blank? out) "refs/remotes/origin/main" out)
        str/trim
        (str/replace #"refs/remotes/origin/" ""))))

(defn ^{:stratum 1} commit-changes!
  "Commit staged changes inside the sandbox container.

   Returns {:success? bool :commit-sha string :error string}"
  [executor env-id commit-message]
  (let [escaped-msg (str/replace commit-message "'" "'\\''")
        commit-r (exec! executor env-id (str "git commit -m '" escaped-msg "'"))]
    (if (result/succeeded? commit-r)
      (let [sha-r (exec! executor env-id "git rev-parse HEAD")]
        (if (result/succeeded? sha-r)
          (result/shell-success {:commit-sha (:output sha-r "")
                                 :output (:output commit-r)})
          ;; The commit itself succeeded, but resolving its sha didn't — do
          ;; NOT report shell-success with an empty/missing :commit-sha, which
          ;; would mislead callers that expect a real sha. Surface the
          ;; rev-parse failure instead.
          (result/shell-failure (:error sha-r) {:commit-sha nil})))
      (result/shell-failure (:error commit-r) {:commit-sha nil}))))

(defn ^{:stratum 1} edit-pr-body!
  "Update the body of PR `pr-number` in `repository` using gh CLI
   (`pr-lookup/pinned-argv`). Used to replace the initial stub body with
   the full PR doc content. Secrets in `body` are replaced with the
   redaction marker first."
  [executor env-id pr-number body repository exec-opts]
  (exec! executor env-id
         (pr-lookup/pinned-argv ["gh" "pr" "edit" (str pr-number) "--body" (or (redaction/redact body) "")]
                                repository)
         exec-opts))

(defn ^{:stratum 1} diff-stats
  "Get staged diff stats via executor. Mirrors git/diff-stats.
   Returns {:additions N :deletions N :files N} or nil."
  [executor env-id]
  (let [r (exec! executor env-id "git diff --cached --numstat")]
    (when (result/succeeded? r)
      (numstat-totals (:output r "")))))

(defn ^{:stratum 1} count-test-defs
  "Count deftest forms in staged changes via executor. Mirrors git/count-test-defs.
   Returns {:added N :removed N} or nil."
  [executor env-id]
  (let [r (exec! executor env-id "git diff --cached -U0")]
    (when (result/succeeded? r)
      (count-deftest (:output r "")))))
