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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git
  "Git inside the capsule for the OCI-CLI executor: the credential env for
   one command, numbered after the container's own git config, the workspace
   bootstrap clone, the workspace git config check every command with a
   credential passes first (`config-checked-exec`), and the exec-fn
   persist and restore run git through."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config
    :refer [git-version-failure listing-argv listing-opts locked-env outside-repository? probe-argv
            probe-opts selector-env-failure version-argv workspace-config-failure]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-merge :as capsule-merge]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container
    :refer [chain-container-command container-exec-fn container-git-count exec-in-container]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :refer [normalize-env]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials
    :refer [combine-git-env credential-git-check git-auth git-config-entries git-credential-env
            git-network-command? git-remote git-trace-off-env]]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} config-checked-exec
  "Run COMMAND, whose OPTS carry a credential, through EXEC!, a
   (fn [cmd opts]) giving an execute! result, once OPTS' env and the
   workspace's git config pass. An env naming another repository or
   system config (`selector-env-failure`) is refused before anything
   runs. Then `version-argv` runs in WORKDIR, the capsule's workspace,
   with `listing-opts` (OPTS' deadline, not its env): git older than
   2.31 or a version that cannot be read (`git-version-failure`) is
   returned in place of the command. Then `listing-argv` runs in
   WORKDIR, and in OPTS' :workdir when it names a directory that differs
   (`listing-opts`), and a refusal from either
   (`workspace-config-failure` for CLONE-URL) is returned in place of the
   command. The second passes as well when that directory is in no
   repository (`outside-repository?`, which runs `probe-argv` there with
   `probe-opts`). A command with no :workdir runs in the capsule's own,
   the workspace. The command runs with
   `locked-env`, after GIT-COUNT (a delay of the container's own entry
   count) when OPTS' env has no count.
   execute!'s credentialed commands and persist and restore's network
   commands (`workspace-exec-fn`) both run through it."
  [exec! command opts workdir clone-url git-count]
  (or (selector-env-failure (:env opts))
      (git-version-failure (exec! version-argv (listing-opts opts workdir)))
      (workspace-config-failure (exec! listing-argv (listing-opts opts workdir)) clone-url)
      (when (and (:workdir opts) (not= workdir (:workdir opts)))
        (let [listed (exec! listing-argv (listing-opts opts (:workdir opts)))]
          (when-not (outside-repository? listed #(exec! probe-argv (probe-opts opts (:workdir opts))))
            (workspace-config-failure listed clone-url))))
      (exec! command (update opts :env locked-env clone-url git-count))))

(defn ^{:stratum 0} workspace-opts
  "persist/restore opts. With a recorded remote, push and fetch target its
   repository URL rather than the capsule's `origin`, which untrusted code
   can repoint at another repository on the same host."
  [opts git-remotes environment-id]
  (if-let [url (some-> git-remotes deref (get-in [environment-id :https-url]))]
    (assoc opts :remote url)
    opts))

(defn ^{:stratum 0} with-git-credentials
  "execute! opts: when they ask for :git-credentials?, `cred-env` (a delay
   of the recorded remote's credential env) joins :env; execute! has
   returned a refused one first (`refused-credential`). Release's
   in-capsule fetch and push use this; since origin carries no credential,
   they are unauthenticated without it. The two GIT_CONFIG_* blocks are
   combined (`combine-git-env`), the caller's last, so a caller's own git
   config, such as release's push retry, is kept and wins. An env left
   holding GIT_CONFIG_* entries gets `git-trace-off-env` last, so a
   caller's own header is not traced when no credential resolved. The
   caller's env is first put in the string→string form the command gets
   (`normalize-env`), so a keyword and a string spelling of one variable
   cannot both reach the command, and a numeric GIT_CONFIG_COUNT reads as
   the text git sees.

   When no credential resolved, or none was asked for, a caller's own
   GIT_CONFIG_* entries (the push retry's, say) are numbered after the
   container's count (`container-count`, a delay read only then), as a
   credential's are, and so is a caller's GIT_CONFIG_COUNT with no entries
   (a count of 0). The container's entries then stay in effect: the
   image's, and the workdir's safe.directory (`workspace/safe-workdir-env`)."
  [opts cred-env container-count]
  (let [env  (normalize-env (:env opts))
        own? (contains? env "GIT_CONFIG_COUNT")
        base (cond-> (if (:git-credentials? opts) @cred-env {})
               own? (update "GIT_CONFIG_COUNT" #(or % (str @container-count))))
        opts (cond-> opts
               (:env opts)                        (assoc :env env)
               (or own? (:git-credentials? opts)) (assoc :env (combine-git-env base env)))]
    (cond-> opts
      (seq (git-config-entries (:env opts))) (update :env merge git-trace-off-env))))

(defn- ^{:stratum 0} capsule-credential-env
  "`git-credential-env` for one command in `container-id`, its GIT_CONFIG_*
   entries numbered after the container's own (`container-git-count`), so
   a trusted launch's or image's tuple (an http.proxy) stays in effect from
   the container env, unsent, and the credential's come last and win.
   `git-trace-off-env` keeps an inherited trace setting from writing the
   header to a file the capsule can read. Reading the count ends at `until`
   (`container-git-count`)."
  [descriptor container-id https-url auth until]
  (let [cred (git-credential-env https-url auth)]
    (if (seq cred)
      (let [container-config {"GIT_CONFIG_COUNT" (str (container-git-count descriptor container-id until))}]
        (merge (combine-git-env container-config cred) git-trace-off-env))
      cred)))

(defn ^{:stratum 0} clone-command
  "The `git clone` argv for CLONE-URL into WORKDIR: of BRANCH, or, with no
   BRANCH, with no --branch, so the clone checks out the remote's default,
   the branch its HEAD names."
  [branch clone-url workdir]
  (-> ["git" "clone"]
      (cond-> branch (into ["--branch" (str branch)]))
      (into ["--" clone-url workdir])))

(defn- ^{:stratum 0} network-command-for
  "`cmd` as a remote command runs with credential env `env`: with no HTTP
   credential, the recorded `remote`'s :https-url becomes its :clone-url,
   the URL `bootstrap-workspace!` actually cloned."
  [cmd env {:keys [https-url clone-url]}]
  (if (or (seq env) (= clone-url https-url))
    cmd
    (replace {https-url clone-url} cmd)))

(defn ^{:stratum 0} refused-credential
  "The result/err `cred-env` (a delay of `remote-credential-env`) holds when
   the call needs a credential (`needed?`) and its token was refused; else
   nil. The delay is forced only when `needed?`. execute!, persist and
   restore return it before any git command, so none runs without its
   credential."
  [needed? cred-env]
  (when needed?
    (let [env @cred-env]
      (when (result/err? env) env))))

(defn ^{:stratum 0} recorded-remote
  "The remote acquire records for persist, restore and credentialed
   commands: `git-remote` of `env-config`, with the :clone-url bootstrap
   used and the capsule's WORKDIR."
  [env-config clone-url workdir]
  (some-> (git-remote env-config) (assoc :clone-url clone-url :workdir workdir)))

(defn ^{:stratum 0} remote-repository
  "`<host>/<owner>/<repo>`, gh's --repo form, for HTTPS-URL, a recorded
   remote's :https-url, or nil when it is not https://<host>/<owner>/<repo>
   with an optional .git. The host holds letters, digits, . and -; the
   owner letters, digits and -, starting with a letter or digit; the
   repository letters, digits and . _ -, and it is not . or .., which
   name no repository."
  [https-url]
  (when-let [[_ host owner repo]
             (re-matches #"https://([A-Za-z0-9.-]+)/([A-Za-z0-9][A-Za-z0-9-]*)/([A-Za-z0-9._-]+?)(?:\.git)?/?"
                         (str https-url))]
    (when-not (#{"." ".."} repo)
      (str host "/" owner "/" repo))))

(def ^{:stratum 0} checked-out-branch-command
  "Args, after `git -C <workdir>`, that print the exact name of the
   branch checked out, with no `heads/` a same-named tag would add, or
   nothing when HEAD is detached or names a branch that does not exist."
  ["for-each-ref" "--format=%(if)%(HEAD)%(then)%(refname:lstrip=2)%(end)" "refs/heads/"])

(def ^{:stratum 0} decode-replacement
  "U+FFFD, the character a UTF-8 decode puts in place of bytes that are
   not UTF-8, as the runtime CLI's output is decoded."
  "\uFFFD")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} cloned-base-branch
  "The base branch of a clone made at BRANCH: BRANCH, or, with none, the
   branch the clone checked out, read by LISTED, the result of
   `checked-out-branch-command` in it. A failed lookup is returned as it
   is. A lookup that prints no branch has no base branch: the clone of a
   remote whose HEAD is detached at a commit no branch points to, or
   names a branch the remote does not have, or of an empty remote. That
   is an error, which names no address: no parse of a URL can know how
   git's config or a remote helper will read it, so none can tell which
   part of it a credential is in. Only empty lines of the lookup's output
   are dropped, not whitespace: git allows a branch name to end in
   non-ASCII whitespace, such as U+2003.

   A branch name that is not valid UTF-8 reaches here decoded, with
   `decode-replacement` in place of its bytes: a name the clone does not
   have. A valid name that holds U+FFFD itself reads the same. A
   looked-up name holding that character is refused either way, with an
   error naming no part of the name; its text gives the way out for
   each. A run that names its branch is not looked up."
  [branch listed]
  (let [checked-out (when (result/ok? listed)
                      (->> (str/split (str (get-in listed [:data :stdout])) #"\n") (remove empty?) first))]
    (cond
      branch               (result/ok (str branch))
      (result/err? listed) listed
      (some-> checked-out (str/includes? decode-replacement))
      (result/err :capsule-default-branch-not-utf8 (messages/t :oci/default-branch-not-utf8))
      checked-out          (result/ok checked-out)
      :else                (result/err :capsule-default-branch-unresolved
                                       (messages/t :oci/default-branch-unresolved)))))

(defn ^{:stratum 1} workspace-exec-fn
  "exec-fn for `workspace/git-persist!` and `git-restore!`. `cred-env` is a
   delay whose env only ls-remote, push and fetch get, so add, status and
   commit, which run hooks and fsmonitor the untrusted workspace defines,
   never see the credential. A network command given a credential runs
   once the workspace's git config passes, with the locks
   (`config-checked-exec`), as execute!'s credentialed commands do; its
   refusal is that step's result. Persist and restore force it before their
   first command only when the call reaches a remote
   (`refused-credential`), so a persist with :push? false resolves no
   token. The credential env itself turns
   hooks and helpers off (`git-credential-config`). When the delay yields
   no HTTP credential, a network command addressed to the recorded
   `remote`'s :https-url goes to its :clone-url instead, the URL
   `bootstrap-workspace!` actually cloned: an SSH clone made with the
   image's key stays on SSH, and a repository cloned over HTTPS stays
   there, anonymously (`network-command-for`)."
  [descriptor container-id workdir cred-env remote]
  (let [exec!      (container-exec-fn descriptor container-id workdir)
        exec-opts! (fn [cmd opts] (exec-in-container descriptor container-id cmd opts (System/nanoTime)))
        git-count  (delay (container-git-count descriptor container-id nil))]
    (fn [cmd]
      (if (git-network-command? cmd)
        (let [env @cred-env
              cmd (network-command-for cmd env remote)]
          (if (seq env)
            (config-checked-exec exec-opts! cmd {:workdir workdir :env env} workdir (:clone-url remote) git-count)
            (exec! cmd env)))
        (exec! cmd nil)))))

(defn ^{:stratum 1} remote-credential-env
  "Credential env (`capsule-credential-env`, ending at `until`) for the git
   remote recorded when `environment-id` was bootstrapped, {} when none
   was recorded, or `git-auth`'s result/err when it refuses the token."
  [descriptor git-remotes environment-id until]
  (if-let [remote (some-> git-remotes deref (get environment-id))]
    (let [auth (git-auth remote)]
      ;; The token is resolved again here, after the clone's check
      ;; (`bootstrap-workspace!`), and this resolution can be refused too.
      ;; The refusal is returned, and the caller fails the command with it
      ;; (`refused-credential`).
      (if (result/err? auth)
        auth
        (capsule-credential-env descriptor environment-id (:https-url remote) auth until)))
    {}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bootstrap-workspace!
  "Clone a git repository into the container workspace after creation.
   Runs git clone, at env-config's :branch or, with none, at the remote's
   default (`clone-command`), and configures git identity. The result's
   :base-branch is that branch, read from the clone when none was named
   (`cloned-base-branch`), never a fixed \"main\". An error there names
   no address.
   Returns a result map with bootstrap metadata. No-op success when
   repo-url is nil (local mode / pre-existing workspace).
   Uses config-based token resolution (profile + env fallback) rather than
   URL-guessing. With a credential, checks the image's git can take it
   (`credential-git-check`), clones the plain URL and hands the credential
   to the clone command alone (`capsule-credential-env`): origin's URL in the
   capsule carries none, and no push URL is set. Clones every branch, so
   release can compare against a base other than the checked-out branch.
   The result carries the :clone-url it cloned, which persist and restore
   fall back to when no token resolves later (`workspace-exec-fn`); a
   token refused later fails them (`refused-credential`).
   A token `git-auth` refuses, one that is not a string, fails the
   bootstrap with its :git-token-invalid error before any command runs.
   With `:workspace/merge-parents`, every parent of a DAG task, the
   clone's branch is the first, and `capsule-merge/merge-parents!` merges
   the others after the git identity is set, so :base-sha is the merge
   commit and the result carries :merged-parents. The clone's branch is
   the base branch, looked up first when the run names none, so the first
   parent must be the remote's default then. Those parents with no
   repo-url to clone are an error, not a no-op."
  [descriptor container-name workdir env-config]
  (if-let [{:keys [repo-url https-url] :as remote} (git-remote env-config)]
    (let [branch    (get env-config :branch)
          auth      (git-auth remote)
          clone-url (if auth https-url repo-url)
          exec!  (container-exec-fn descriptor container-name "/"
                                    :error-on-failure? true
                                    :error-prefix (messages/t :oci/bootstrap-failed)
                                    :sanitize? true)
          clone-cmd (clone-command branch clone-url workdir)
          base   (-> (cond
                       (result/err? auth) auth
                       auth (credential-git-check (exec! ["git" "--version"]))
                       :else (result/ok nil))
                     (chain-container-command
                      #(exec! clone-cmd (capsule-credential-env descriptor container-name https-url auth nil)))
                     ;; Use --local (not --global) since container rootfs is read-only
                     (chain-container-command
                      #(exec! ["git" "-C" workdir "config" "user.email" "miniforge@miniforge.ai"]))
                     (chain-container-command
                      #(exec! ["git" "-C" workdir "config" "user.name" "miniforge"]))
                     (chain-container-command
                      #(cloned-base-branch branch
                                           (when-not branch
                                             (exec! (into ["git" "-C" workdir] checked-out-branch-command))))))
          merged (chain-container-command
                  base
                  ;; The branch the clone checked out, its default included.
                  #(capsule-merge/merge-parents! descriptor container-name workdir
                                                 (assoc env-config :branch (:data base))))
          sha-r  (when (result/ok? merged) (exec! ["git" "-C" workdir "rev-parse" "HEAD"]))]
      (cond
        (result/err? merged) merged
        ;; MERGED is merge-parents!'s result: nil data, or the parents it
        ;; merged.
        (result/ok? sha-r) (let [base-sha (str/trim (get-in sha-r [:data :stdout] ""))]
                             (result/ok (merge (cond-> {:base-branch (:data base) :clone-url clone-url}
                                                 (seq base-sha) (assoc :base-sha base-sha))
                                               (:data merged))))
        :else sha-r))
    (if (capsule-merge/parents-given? env-config)
      (result/err :merge-parents-without-repo (messages/t :oci/merge-parents-without-repo)
                  {:merge/parents (:workspace/merge-parents env-config)})
      (result/ok nil))))
